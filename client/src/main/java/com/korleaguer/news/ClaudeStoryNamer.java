package com.korleaguer.news;

import com.anthropic.models.messages.OutputConfig;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;

import java.time.Clock;
import java.util.HashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Optional;
import java.util.regex.Matcher;
import java.util.regex.Pattern;
import java.util.stream.Collectors;
import java.util.stream.IntStream;

/**
 * Claude로 기사 제목 묶음에 이야기 이름을 붙인다(이슈 #618, 요약과 같은 모델). 답은 기사마다 한 줄
 * '번호: 제목이 말하는 일 → 이야기 이름'(묶이지 않으면 '없음')이다(JSON 없이 줄로 읽는다).
 */
public final class ClaudeStoryNamer implements StoryNamer {

    /**
     * 지시문과 요청 틀의 판. 바꾸면 올린다(기사마다 적은 판과 다르면 최근 기사를 다시 붙인다).
     * s1: 운영 기사 240건으로 네 번 고쳐 정했다. 이름만 쓰게 하면 모델이 이유를 이름 자리에 길게 쓰거나 '김혜성 다저스 입지'
     * 하나에 18건을 몰았다. '제목이 말하는 일'을 먼저 짧게 쓰게 하고 이름의 끝말(트레이드설, 영입, 자리 경쟁 등)마다 언제
     * 쓰는지를 적었더니, 다섯 번 돌려 최근 7일 상위 5개 이름이 모두 같았다
     */
    static final String PROMPT_VERSION = "s1";
    /** story_model 칸 길이(V42 마이그레이션 varchar(50)) */
    static final int MAX_VERSION = 50;
    /** 이름 길이. 짧으면 선수 이름이나 넓은 말이고, 길면 알약에 들어가지 않는다 */
    static final int MIN_NAME = 4;
    static final int MAX_NAME = 14;
    /** 40건이면 보통 2,000토큰 안쪽이다 */
    static final long MAX_TOKENS = 4000;
    static final OutputConfig.Effort EFFORT = OutputConfig.Effort.LOW;
    /** 예시 제목은 여기까지만 보낸다(어느 사건인지 알아보면 된다) */
    static final int MAX_EXAMPLE = 60;

    static final String SYSTEM = """
            너는 한국 야구 기사 제목 목록을 읽고, 같은 사건을 다루는 기사끼리 같은 '이야기 이름'을 붙인다. 야구 팬이 뉴스 화면에서 이름만 보고 "아, 그 얘기" 하고 눌러 볼 수 있어야 한다.

            이야기란 며칠 동안 여러 기사가 따라가는 한 사건이나 화제다(어느 선수의 영입, 복귀설, 트레이드설, 계약 평가, 부상, 리그 전체의 일).

            기사마다 두 가지를 정한다.
            1. 제목이 맨 앞에 내세운 일을 15자 안쪽으로 줄인다(누가 + 무슨 일). 따옴표 속 꾸밈말('충격', '날벼락')과 곁들인 화제는 버린다.
            2. 그 일의 이야기 이름을 고른다. '이미 있는 이야기'나 이 목록에서 쓴 이름 가운데 바로 그 일이면 글자 하나 바꾸지 않고 그대로 쓴다. 없으면 새로 짓는다. 이 목록에 같은 일을 다루는 기사가 하나뿐이면 '없음'이라고 쓴다.

            이름의 '무슨 일'은 제목이 실제로 말하는 일이어야 한다. 선수가 같다는 이유만으로 붙이지 않는다.
            - '○○ 트레이드설': 그 선수를 다른 팀에 보낸다, 다른 팀이 데려간다, 데려가라는 말이 있다. 자리가 없다는 말이 함께 있어도 트레이드를 말하면 여기다.
            - '○○ 방출설': 그 선수를 방출한다, DFA한다, 내보낸다는 말이 있다. 자리가 좁다, 포기하지 않았다는 말은 방출설이 아니다.
            - '(팀) ○○ 영입': 그 팀이 다른 선수를 데려왔거나 데려온다. 그 영입으로 우리 선수의 자리가 흔들린다는 기사도 여기다. 이름 앞에는 데려온 팀을 쓴다('다저스 토로 영입').
            - '○○ 복귀설', '(팀) 복귀설': 옛 팀이나 리그로 돌아온다, 돌아오지 않는다는 말이 있다.
            - '○○ 계약 혹평', '○○ 계약 호평': 맺은 계약이 나쁘다, 좋다고 따진다.
            - '○○ 타격 숙제', '○○ 수비 혹평'처럼 실력을 따지는 이야기: 타격·수비·성적의 모자란 점이나 고칠 점을 말한다.
            - '○○ 자리 경쟁': 그 선수의 자리·로스터·출전 시간이 줄거나 다투게 된다고 말한다. 트레이드, 방출, 영입, 실력 이야기가 앞에 있으면 여기가 아니라 그쪽이다.
            - 부상, 수술, 포스팅, 새 계약, 리그의 일(직장폐쇄, 규칙 변경)도 같은 식으로 짓는다.
            - 행사, 시상식, 인터뷰 한마디, 훈련 근황, 팬 반응, 옛날이야기는 '없음'이다. 억지로 묶지 않는다.

            이름 짓는 법:
            - '누가(어디) + 무슨 일'로 4~14자. 예: '키움 복귀설', '다저스 토로 영입', '이정후 트레이드설', '김하성 계약 혹평', 'MLB 직장폐쇄'.
            - 팀 이름은 한글로 쓴다('SD'가 아니라 '샌디에이고').
            - 선수 이름만('김혜성'), 넓은 주제만('트레이드', '계약', '수비', '다저스'), 느낌 말만('충격', '위기') 쓰지 않는다.
            - '논란', '소식', '상황', '발언', '관련', '평가'처럼 무슨 일인지 흐린 말로 끝내지 않는다.
            - 같은 일을 다르게 부르는 이름을 둘 만들지 않는다('토로 영입'과 '다저스 내야 보강'은 하나로).

            답은 기사마다 한 줄, '번호: 제목이 말하는 일 → 이야기 이름'만 쓴다. 모든 번호에 답한다. 답 예시:
            1: 토론토가 김혜성 영입 추천받음 → 김혜성 트레이드설
            2: 다저스가 토로와 마이너 계약 → 다저스 토로 영입
            3: 이정후 자선 행사 참석 → 없음
            """;
    static final String USER_MESSAGE = "이미 있는 이야기:\n%s\n\n기사:\n%s";

    /** '3: 다저스가 토로와 계약 → 다저스 토로 영입' 줄. 번호 뒤는 쌍점·마침표·괄호 */
    private static final Pattern LINE = Pattern.compile("^\\s*(\\d{1,4})\\s*[:：.)]\\s*(.+?)\\s*$");
    private static final Pattern ARROW = Pattern.compile("→|->");
    /** 굵은 글씨·백틱 같은 꾸밈 표시(답을 읽기 전에 지운다) */
    private static final Pattern MARKUP = Pattern.compile("[*`_]");
    /** 이름 앞뒤의 따옴표와 마침표 */
    private static final Pattern WRAPPING = Pattern.compile("^[\\s\"“”'‘’.]+|[\\s\"“”'‘’.]+$");
    private static final Pattern HANGUL = Pattern.compile("[가-힣]");
    private static final String NONE = "없음";

    private static final Logger log = LoggerFactory.getLogger(ClaudeStoryNamer.class);

    private final ClaudeMessages claude;
    private final String model;

    ClaudeStoryNamer(ClaudeBackend backend, String model, Clock clock) {
        if (!fitsRecord(model)) {
            throw new IllegalArgumentException("story model name is too long to record: " + versionOf(model));
        }
        this.claude = new ClaudeMessages(backend, model, "news", "story naming", clock);
        this.model = model;
    }

    /** 이 모델로 붙인 판이 story_model 칸(50자)에 들어가나 */
    public static boolean fitsRecord(String model) {
        return versionOf(model).length() <= MAX_VERSION;
    }

    static String versionOf(String model) {
        return model + "/" + PROMPT_VERSION;
    }

    @Override
    public boolean enabled() {
        return claude.enabled();
    }

    @Override
    public String version() {
        return versionOf(model);
    }

    @Override
    public Map<Integer, Optional<String>> name(List<KnownStory> known, List<Headline> headlines) {
        ClaudeMessages.Reply reply = claude.ask(SYSTEM, MAX_TOKENS, EFFORT, userMessage(known, headlines));
        // 거절이나 길이 제한에 잘린 답은 믿지 않는다(마지막 이름이 중간에 끊겼을 수 있다)
        if (reply.refused() || reply.truncated()) {
            log.warn("news: the story answer was {}", reply.refused() ? "refused" : "cut off");
            return Map.of();
        }
        return parse(reply.text(), headlines.size());
    }

    static String userMessage(List<KnownStory> known, List<Headline> headlines) {
        String stories = known.isEmpty() ? "(아직 없음)" : known.stream()
                .map(s -> "- " + s.name() + " (" + s.count() + "건, 예: " + Texts.cut(oneLine(s.example()), MAX_EXAMPLE) + ")")
                .collect(Collectors.joining("\n"));
        String articles = IntStream.range(0, headlines.size())
                .mapToObj(i -> (i + 1) + ". [" + String.join("·", headlines.get(i).players()) + "] "
                        + oneLine(headlines.get(i).title()))
                .collect(Collectors.joining("\n"));
        return String.format(Locale.ROOT, USER_MESSAGE, stories, articles);
    }

    private static String oneLine(String title) {
        return title.strip().replaceAll("\\s+", " ");
    }

    /** 답을 읽는다. 1~size 밖의 번호와 모양이 다른 줄은 무시하고, 같은 번호가 또 나오면 나중 줄을 쓴다(모델이 고쳐 쓴 답) */
    static Map<Integer, Optional<String>> parse(String answer, int size) {
        Map<Integer, Optional<String>> out = new HashMap<>();
        for (String raw : answer.split("\\R")) {
            Matcher m = LINE.matcher(MARKUP.matcher(raw).replaceAll(""));
            if (!m.matches()) {
                continue;
            }
            int number = Integer.parseInt(m.group(1));
            if (number < 1 || number > size) {
                continue;
            }
            String[] parts = ARROW.split(m.group(2));
            out.put(number - 1, parts.length == 0 ? Optional.empty() : storyName(parts[parts.length - 1]));
        }
        return out;
    }

    /** 쓸 수 있는 이름이면 그 이름, '없음'이거나 길이가 맞지 않거나 한글이 없으면 빈 값 */
    static Optional<String> storyName(String text) {
        String name = WRAPPING.matcher(text).replaceAll("");
        // '없음 (한 건뿐)'처럼 까닭을 덧붙인 답도 '없음'이다
        if (name.startsWith(NONE)) {
            return Optional.empty();
        }
        if (name.length() < MIN_NAME || name.length() > MAX_NAME || !HANGUL.matcher(name).find()) {
            log.info("news: dropped an unusable story name '{}'", Texts.cut(name, MAX_EXAMPLE));
            return Optional.empty();
        }
        return Optional.of(name);
    }
}
