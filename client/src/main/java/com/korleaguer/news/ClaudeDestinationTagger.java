package com.korleaguer.news;

import com.anthropic.client.AnthropicClient;
import com.anthropic.models.messages.OutputConfig;
import com.korleaguer.domain.NewsArticle;
import com.korleaguer.domain.NewsDestination;
import com.korleaguer.support.MlbTeams;
import com.korleaguer.support.TeamNames;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;

import java.util.ArrayList;
import java.util.Arrays;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Optional;
import java.util.regex.Matcher;
import java.util.regex.Pattern;
import java.util.stream.Collectors;

/**
 * Claude로 기사에서 행선지로 거론된 구단을 고른다(요약과 같은 모델, 기본값은 application.properties). 요약(3~4문장)과 제목만 보내서
 * 한 건에 요약보다 훨씬 싸다. 답은 (MLB 선수만) 첫 줄 '소식: 트레이드설' 같은 이적 소식 종류(이슈 #504), 한 줄에
 * '약어 +' 또는 '약어 -'(없으면 '없음')와 마지막 줄
 * '주인공: 예/아니오'(이 선수가 주인공인 기사인지, 이슈 #129·#131)다(JSON 없이 줄로 읽는다). 포스팅 선수와 MLB 선수는
 * '주인공' 기준이 달라 지시문과 판을 따로 둔다(이슈 #139).
 */
public final class ClaudeDestinationTagger implements DestinationTagger {

    /** 포스팅 선수 지시문(SYSTEM) 판. 바꾸면 올린다(기사마다 적은 판과 다르면 다시 고른다) */
    static final String PROMPT_VERSION = "d3";
    /** MLB 선수 지시문(SYSTEM_MLB) 판. 바꾸면 올린다 */
    static final String MLB_PROMPT_VERSION = "m4";
    /** destinations_model 칸 길이(V18 마이그레이션 varchar(50)) */
    static final int MAX_VERSION = 50;
    static final long MAX_TOKENS = 300;
    static final OutputConfig.Effort EFFORT = OutputConfig.Effort.LOW;

    static final String SYSTEM = """
            너는 야구 기사를 읽고, 기사가 다루는 한국 선수가 다음에 갈 MLB 구단(행선지) 후보로 어느 구단이 거론됐는지 고른다.
            제목과 기사를 모두 본다. 제목에 나온 구단도 빠뜨리지 않는다(예: '필라델피아 동반 이적 가능성'이면 필라델피아).

            구단 적는 법(한 줄에 한 구단, 약어는 아래 표의 것만):
            - 그 선수를 원한다, 관심이 있다, 잘 맞는다, 함께 데려갈 수 있다, 갈 가능성이 있다고 본 구단: '약어 +'
            - 그 선수가 필요 없다, 관심이 없다, 가지 않을 것이라고 본 구단: '약어 -'
            - 거론된 구단이 없으면 '없음'만 쓴다.

            적지 않는 것:
            - 다른 선수 이야기로만 나온 구단(그 선수와 함께 데려간다는 이야기면 적는다)
            - 사람 이름(예: '워싱턴 코치'의 워싱턴은 사람이다), 비교로만 나온 구단, 그 선수의 지금·옛 소속
            - KBO·일본 구단

            마지막 줄: 이 기사가 그 선수 이야기인지.
            - '주인공: 예' — 그 선수의 MLB 진출(포스팅·계약·관심 구단·평가·전망)을 다룬다. 다른 선수와 비교하거나
              코치·동료와의 인연을 다뤄도, 그 선수의 MLB 진출 이야기면 '예'다.
            - '주인공: 아니오' — 주제가 다른 이야기이고 그 선수 이름은 곁들여 나올 뿐이다
              (예: 그 선수가 떠난 KBO 자리를 누가 채울지, KBO 구단의 FA 영입 사정, 다른 선수의 계약 이야기).

            다른 말은 쓰지 않는다.

            약어 표:
            %s
            """;
    /**
     * MLB 선수(명단 선수, FA 포함) 지시문(이슈 #139). 포스팅 선수 지시문은 'MLB 진출'이 주인공이라, 이미 MLB에 있는 선수의
     * 코치 영입·자리 경쟁자 이동 기사를 빼고 다른 선수 계약에 '한솥밥'으로만 나온 기사를 남기기도 했다.
     * 운영 기사 72건에 두 번 돌려 69건이 같은 답이었다('아니오'는 곁들여 이름만 나온 경우로 좁히고, 헷갈리면 '예').
     * m2(이슈 #504): 첫 줄에 이적 소식 종류('소식: 트레이드설' 등)를 더하고, 구단은 그 선수가 갈 곳으로 구체적으로 거론된
     * 곳만 고르게 했다. m1은 계약된 선수에게 지난 일(2024년 선택 이유)·구단의 거래 상대 팀을 붙였다.
     * m3(이슈 #506): m2는 운영 기사에서 그 선수의 구단이 동료를 트레이드하는 기사를 그 선수의 트레이드설로, 동료의 계약과
     * 지난 계약 평가를 그 선수의 계약으로 나눴다. 종류를 고르기 전에 '팀을 옮기는 사람이 그 선수 본인인가'를 먼저 보게 하고,
     * 틀린 모양을 '아닌 것'으로 적었다.
     * m4(이슈 #568): 방출 이야기(지명 할당·방출·논텐더 가능성)를 트레이드설에서 떼어 '방출설'로 나눈다. m3는 김혜성 '다저스
     * 방출설'(운영 기사 1079·1076)을 트레이드설로 나눴다. 방출설만 더한 첫 지시문은 동료의 DFA, 같은 자리 영입, FA 선수의 영입
     * 검토까지 방출설로 나눠, 그 선수를 두고 방출을 분명히 말할 때만 쓰게 좁혔다
     */
    static final String SYSTEM_MLB = """
            너는 야구 기사를 읽고, 기사가 다루는 한국 선수(지금 MLB 구단 소속이거나 FA인 선수)의 이적 소식을 나눈다. 제목과 기사를 모두 본다.

            먼저 이 기사에서 팀을 옮기는(옮길 수 있는) 사람이 누구인지 본다. 트레이드설·방출설·이적설·계약은 그 선수 본인이 팀을
            옮기는 이야기에만 쓴다. 기사에 트레이드나 계약이 나와도 옮기는 사람이 다른 선수면 그 선수의 이적 소식이 아니다.

            첫 줄은 '소식: ' 뒤에 아래 여섯 중 하나를 쓴다.
            - 트레이드설: 그 선수 본인이 지금 구단에서 다른 구단으로 트레이드될 수 있다는 이야기(가능성, 전망, 루머, 트레이드 후보,
              관심 구단).
            - 방출설: 그 선수 본인이 지금 구단에서 방출될 수 있다고 기사가 분명히 말하는 이야기(지명 할당(DFA), 방출, 논텐더,
              남은 연봉을 주고 내보낼 가능성). '방출', 'DFA', '논텐더', '내보낸다' 같은 말이 그 선수를 두고 나와야 한다.
              트레이드와 방출이 함께 거론되면 기사가 더 무게를 두는 쪽을 고른다.
            - 이적설: FA인 그 선수 본인이 어느 구단과 계약할지 거론되는 이야기(관심 구단, 행선지 전망, 예상 계약).
            - 계약: 그 선수 본인의 새 계약이 이번에 실제로 맺어졌다(FA 계약, 재계약, 연장 계약, 그 선수의 트레이드 확정).
            - 팀 영입: 그 선수의 구단이 그 선수와 같은 자리(포지션) 선수를 데려왔거나 데려오려 해서 그 선수의 자리가 흔들린다는 이야기.
            - 없음: 위 다섯이 아니다(성적, 평가, 부상, 훈련, 행사, 코치 영입, 다른 선수 이야기). 이적 이야기가 한두 마디 곁들여
              나올 뿐이면 없음.

            헷갈리기 쉬운 것(이렇게 고른다):
            - 그 선수의 구단이 동료를 다른 구단에 트레이드한다, 트레이드를 논의한다 → 없음(그 선수는 옮기지 않는다).
            - 그 선수의 구단이 다른 선수를 트레이드·FA 계약으로 데려왔다, 데려오려 한다 → 같은 자리면 팀 영입, 아니면 없음.
              그 선수의 자리가 흔들린다, 마이너로 갈 수 있다는 이야기도 팀 영입이다. 그 선수를 방출할 수 있다고 분명히 말할 때만 방출설.
            - 그 선수의 동료나 옛 동료가 방출·DFA됐다, 될 수 있다 → 없음. 그 선수가 방출 위기를 넘겼다, 로스터에 남았다 → 없음.
            - FA인 선수는 방출될 구단이 없다 → 방출설을 쓰지 않는다.
            - 다른 선수가 그 선수의 구단과 계약해 동료가 됐다('○○와 한솥밥') → 같은 자리면 팀 영입, 아니면 없음.
            - 다른 선수의 계약이나 이적 전망을 그 선수와 견준다('○○와 비슷한 계약') → 없음.
            - 그 선수가 몇 년 전에 맺은 계약을 평가한다(최악의 계약, 몸값 부담), 계약 당시 뒷이야기, 보너스·배당금 → 없음.
              단 그 계약 때문에 그 선수를 트레이드해야 한다, 팔릴 수 있다는 이야기면 트레이드설, 내보낼 수 있다는 이야기면 방출설.
            - 이미 이번 겨울 계약을 마친 선수의 옛 구단이나 다른 구단 사정 → 없음. 새 구단에서의 기대·평가 → 계약이 아니라 없음
              (계약을 처음 알리거나 계약 내용을 다루는 기사만 계약).

            그다음 줄부터 구단을 한 줄에 하나씩 적는다(약어는 아래 표의 것만).
            - 트레이드설·방출설·이적설: 그 선수를 원한다, 관심이 있다, 그 선수가 갈 곳으로 구체적으로 거론한 구단은 '약어 +',
              그 선수가 필요 없다고 한 구단은 '약어 -'.
            - 계약: 그 선수가 계약한 구단을 '약어 +'.
            - 팀 영입·없음: 구단을 적지 않는다. 적을 구단이 없으면 아무것도 적지 않는다.

            적지 않는 것:
            - 그 선수가 지금 뛰는 구단(계약 소식이 아니면), FA 선수가 직전에 뛴 구단(재계약 소식이 아니면)
            - 그 선수의 구단이 다른 선수를 사고판 상대 구단, 다른 선수 이야기로만 나온 구단
            - 지난 일로만 나온 구단(예: 몇 년 전 계약 때 그 선수를 원했던 구단), 비교로만 나온 구단,
              사람 이름(예: '워싱턴 코치'의 워싱턴)
            - KBO·일본 구단

            마지막 줄은 늘 '주인공: 예' 또는 '주인공: 아니오'다. 그 선수의 팬이 이 기사를 '내 선수 소식'으로 읽겠는지 답한다.
            - '주인공: 아니오'는 다른 선수가 주인공이고 그 선수는 곁들여 이름만 나올 때만 쓴다:
              · 다른 선수가 그 선수의 팀과 계약해 '한솥밥'을 먹게 됐다
              · 다른 선수(일본 선수 등)를 소개하며 그 선수와 견주기만 한다('○○를 넘을까', '○○처럼')
              · 그 선수가 떠난 옛 팀이 다른 선수로 빈자리를 채운다
            - 나머지는 모두 '주인공: 예'다. 그 선수의 계약·FA·트레이드·관심 구단·평가·전망·부상·기록은 물론, 코치 영입이나
              경쟁자 이동처럼 그 선수의 자리와 출전 기회에 영향을 주는 이야기도 '예'다. 헷갈리면 '예'.

            다른 말은 쓰지 않는다. 답 예시:
            소식: 트레이드설
            TEX +
            주인공: 예

            약어 표:
            %s
            """;
    static final String USER_MESSAGE = "선수: %s\n제목: %s\n\n기사:\n%s";
    /** 요약은 1200자 안쪽이다. 앞부분만 있는 기사도 이만큼이면 된다 */
    static final int MAX_TEXT = 2000;

    /**
     * 한 줄의 앞머리: 글머리표(-·*·•·번호) 뒤 구단(약어 또는 한글 이름)과 방향 부호. 운영에서 거론이 있을 때 모델이
     * 'NYM +: 메츠 관심', '**NYM +**', 'NYM (+)'처럼 꾸며 답해 처음 규칙이 놓쳤다(이슈 #123). 부호 뒤는 무엇이 와도 된다
     */
    private static final Pattern LINE = Pattern.compile(
            "^\\s*(?:[-*•·]\\s+|\\d+[.)]\\s*)?([A-Za-z]{2,3}|[가-힣A-Z][가-힣A-Z ]*[가-힣])\\s*[:：]?\\s*[(（\\[]?\\s*([+\\-−])");
    /** 굵은 글씨·백틱 같은 꾸밈 표시(답을 읽기 전에 지운다) */
    private static final Pattern MARKUP = Pattern.compile("[*`_]");
    private static final Pattern NONE = Pattern.compile("^\\s*없음\\s*[.]?\\s*$");
    /** '소식: 트레이드설' 줄(이슈 #504). '없음'이나 모르는 말이면 종류 없음 */
    private static final Pattern MOVE = Pattern.compile("^\\s*(?:[-*•·]\\s+|\\d+[.)]\\s*)?소식\\s*[:：]\\s*(\\S+(?:\\s영입)?)");
    /** 첫 줄 '주인공: 예/아니오'(이슈 #129) */
    private static final Pattern ABOUT = Pattern.compile("^\\s*(?:[-*•·]\\s+|\\d+[.)]\\s*)?주인공\\s*[:：]?\\s*(예|아니오|아니요)");
    private static final Logger log = LoggerFactory.getLogger(ClaudeDestinationTagger.class);

    private final ClaudeMessages claude;
    private final String model;
    private final String system;
    private final String systemMlb;

    public ClaudeDestinationTagger(AnthropicClient client, String model) {
        if (!fitsRecord(model)) {
            throw new IllegalArgumentException("destination model name is too long to record: " + versionOf(model, Kind.MLB));
        }
        this.claude = new ClaudeMessages(client, model, "news", "destination tagging is off until restart");
        this.model = model;
        this.system = String.format(Locale.ROOT, SYSTEM, teamTable());
        this.systemMlb = String.format(Locale.ROOT, SYSTEM_MLB, teamTable());
    }

    /** 이 모델로 고른 판이 destinations_model 칸(50자)에 들어가나(두 처지 모두) */
    public static boolean fitsRecord(String model) {
        return Arrays.stream(Kind.values()).allMatch(kind -> versionOf(model, kind).length() <= MAX_VERSION);
    }

    static String versionOf(String model, Kind kind) {
        return model + "/" + (kind == Kind.POSTING ? PROMPT_VERSION : MLB_PROMPT_VERSION);
    }

    /** 'NYM 뉴욕 메츠' 줄 30개 */
    static String teamTable() {
        return MlbTeams.abbreviations().stream()
                .map(a -> a + " " + TeamNames.korean(a, a))
                .collect(Collectors.joining("\n"));
    }

    @Override
    public boolean enabled() {
        return claude.enabled();
    }

    @Override
    public String version(Kind kind) {
        return versionOf(model, kind);
    }

    @Override
    public Optional<Tagging> tag(String player, Kind kind, String title, String text) {
        ClaudeMessages.Reply reply = claude.ask(kind == Kind.POSTING ? system : systemMlb, MAX_TOKENS, EFFORT,
                userMessage(player, title, text));
        // 거절이나 길이 제한에 잘린 답은 믿지 않는다(뒤쪽 구단 줄을 잃었을 수 있다). 기사 탓 실패로 센다
        if (reply.refused() || reply.truncated()) {
            return Optional.empty();
        }
        String answer = reply.text();
        Optional<Tagging> picked = parse(answer);
        if (picked.isEmpty()) {
            // 읽지 못한 답의 모양을 보고 규칙을 고칠 수 있게 앞부분만 남긴다(기사 내용이 아니라 모델의 답이다)
            String shown = answer.replaceAll("\\R", " ⏎ ");
            log.warn("news: could not read the destination answer for '{}': {}", title,
                    shown.length() > 160 ? shown.substring(0, 160) + "…" : shown);
        }
        return picked;
    }

    static String userMessage(String player, String title, String text) {
        String body = text == null ? "" : text.strip();
        if (body.length() > MAX_TEXT) {
            body = body.substring(0, MAX_TEXT);
        }
        return String.format(Locale.ROOT, USER_MESSAGE, player, title, body.isEmpty() ? "(제목만 있다)" : body);
    }

    /**
     * 답을 읽는다. 표에 있는 약어 줄만 받고(SFG 같은 다른 약어는 대표 약어로, 부호 뒤 덧붙인 설명은 무시), 한 구단은 처음 나온 줄만 받는다.
     * '없음'이면 빈 목록. 읽을 줄이 하나도 없으면 empty(기사 탓 실패로 센다)
     */
    static Optional<Tagging> parse(String answer) {
        if (answer == null) {
            return Optional.empty();
        }
        Map<String, NewsDestination.Stance> picked = new LinkedHashMap<>();
        boolean none = false;
        Boolean aboutPlayer = null;
        NewsArticle.MoveKind moveKind = null;
        boolean moveRead = false;
        for (String raw : answer.split("\\R")) {
            String line = MARKUP.matcher(raw).replaceAll("");
            Matcher move = MOVE.matcher(line);
            if (move.find()) {
                moveKind = moveKind(move.group(1));
                moveRead = true;
                continue;
            }
            Matcher about = ABOUT.matcher(line);
            if (about.find()) {
                aboutPlayer = about.group(1).equals("예");
                continue;
            }
            if (NONE.matcher(line).matches()) {
                none = true;
                continue;
            }
            Matcher m = LINE.matcher(line);
            if (!m.find()) {
                continue;
            }
            String team = team(m.group(1).trim());
            if (team == null) {
                continue;
            }
            NewsDestination.Stance stance = m.group(2).equals("+") ? NewsDestination.Stance.LINKED : NewsDestination.Stance.DOUBTED;
            picked.putIfAbsent(team, stance);
        }
        // 구단 줄도 '없음'도 '주인공'·'소식' 줄도 없으면 읽지 못한 답이다. '주인공'·'소식' 줄만 있으면 거론된 구단이 없는 것으로 본다
        if (picked.isEmpty() && !none && aboutPlayer == null && !moveRead) {
            return Optional.empty();
        }
        List<Destination> out = new ArrayList<>();
        picked.forEach((team, stance) -> out.add(new Destination(team, stance)));
        return Optional.of(new Tagging(List.copyOf(out), aboutPlayer, moveKind));
    }

    /** '소식:' 뒤의 말 → 종류. '없음'이나 모르는 말이면 null */
    static NewsArticle.MoveKind moveKind(String word) {
        return switch (word.replace(" ", "")) {
            case "트레이드설" -> NewsArticle.MoveKind.TRADE_RUMOR;
            case "방출설" -> NewsArticle.MoveKind.RELEASE_RUMOR;
            case "이적설" -> NewsArticle.MoveKind.FA_RUMOR;
            case "계약" -> NewsArticle.MoveKind.SIGNED;
            case "팀영입" -> NewsArticle.MoveKind.TEAM_ADDITION;
            default -> null;
        };
    }

    /** 약어(SFG 같은 다른 약어도) 또는 표의 한글 이름 → 대표 약어. MLB 구단이 아니면 null */
    static String team(String name) {
        String abbreviation = MlbTeams.canonical(name.toUpperCase(Locale.ROOT));
        if (abbreviation != null) {
            return abbreviation;
        }
        return MlbTeams.abbreviations().stream()
                .filter(a -> TeamNames.korean(a, a).equals(name))
                .findFirst()
                .orElse(null);
    }
}
