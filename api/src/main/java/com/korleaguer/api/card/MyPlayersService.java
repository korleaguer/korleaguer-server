package com.korleaguer.api.card;

import com.korleaguer.api.season.GameStat;
import com.korleaguer.api.season.LevelTotals;
import com.korleaguer.api.season.PeriodHitting;
import com.korleaguer.api.season.PeriodPitching;

import com.korleaguer.api.season.LeagueEnv;

import com.korleaguer.api.BadRequestException;

import com.korleaguer.api.game.GameLine;
import com.korleaguer.api.game.GameLineAssembler;
import com.korleaguer.api.player.PlayerSummary;
import com.korleaguer.api.player.RosterMember;
import com.korleaguer.api.player.RosterProfiles;
import com.korleaguer.api.records.GameBuzz;
import com.korleaguer.api.records.GameBuzzFinder;
import com.korleaguer.api.season.HitterSeason;
import com.korleaguer.api.season.LeagueEnvironments;
import com.korleaguer.api.season.MinorRecords;
import com.korleaguer.api.season.PeriodRates;
import com.korleaguer.api.season.PitcherSeason;
import com.korleaguer.api.season.PitchingForm;
import com.korleaguer.api.season.RecentForm;
import com.korleaguer.api.season.SeasonStats;
import com.korleaguer.api.season.TeamSection;

import com.korleaguer.config.CurrentSeason;
import com.korleaguer.config.DataMode;
import com.korleaguer.config.ResponseCaches;
import com.korleaguer.domain.AffiliationRepository;
import com.korleaguer.domain.Appearance;
import com.korleaguer.domain.AppearanceRepository;
import com.korleaguer.domain.Game;
import com.korleaguer.domain.GameRepository;
import com.korleaguer.domain.Level;
import com.korleaguer.domain.MinorGameLog;
import com.korleaguer.domain.MinorGameLogRepository;
import com.korleaguer.domain.Player;
import com.korleaguer.domain.PlayerMoveRepository;
import com.korleaguer.domain.PlayerRepository;
import com.korleaguer.domain.Role;
import com.korleaguer.domain.SeasonDates;
import com.korleaguer.domain.SeasonDatesRepository;
import com.korleaguer.domain.SeasonType;
import com.korleaguer.domain.Team;
import com.korleaguer.support.GameStatus;
import com.korleaguer.support.KoreanTime;
import com.korleaguer.support.MlbTime;
import org.jspecify.annotations.Nullable;
import org.springframework.cache.Cache;
import org.springframework.cache.CacheManager;
import org.springframework.cache.annotation.Cacheable;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

import java.time.Clock;
import java.time.Duration;
import java.time.Instant;
import java.time.LocalDate;
import java.time.temporal.ChronoUnit;
import java.util.ArrayList;
import java.util.Comparator;
import java.util.HashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.Optional;
import java.util.Set;
import java.util.function.Function;

/**
 * GET /api/my(내 선수). 고른 선수마다 기간 합계, 시즌 타율·평균자책점, 연속 기록, 경기 한 줄 기록을 모은다.
 * <ul>
 *   <li>기간: 선수마다 정한다(periodOf). 보통은 한국 날짜로 오늘까지 days일이다. 최근 days일에 구단 경기(메이저에
 *       있을 때)도 본인 출전도 없으면(구단 시즌이 끝났거나 마이너에 있음) 그 선수가 마지막으로 뛴 날까지 days일로
 *       당긴다(isFallback=true). 시즌 중 구단은 경기하는데 본인이 빠졌으면(부상·벤치) 당기지 않고 결장을 그대로 보인다.</li>
 *   <li>기간 합계는 기간 안에 뛴 경기(경기 한 줄에서 played=true인 경기)로 센다.</li>
 *   <li>시즌 타율·평균자책점은 선수 페이지와 같은 정규시즌 값이다.</li>
 *   <li>최근 폼 요약(이슈 #33): 상태 배지(CardStatuses), 출전 줄·한 줄 소식(FormFacts)을 붙인다.
 *       부상자 명단(메이저)이면 기간을 이번 시즌 마지막 출전까지로 당기고(다치기 전), 오른 뒤 마이너 재활 경기를 뛰었으면
 *       재활 경기를 보이며, 마이너에 있으면 큰 숫자·막대를 마이너 기록으로 채우고, FA·시즌 끝이면 시즌 합계(메이저·마이너)를
 *       준다. 상태·소식은 끝난 경기로만 정한다(진행 중 경기의 중간 기록으로 바뀌지 않게).</li>
 * </ul>
 * 카드는 선수·기간마다(ResponseCaches.CARD_CACHE), 응답은 선수 조합(ids 글자 그대로)과 days마다(ResponseCaches.MY_CACHE) 캐시한다.
 * 처음 보는 조합도 카드를 모으기만 하면 된다. 데이터나 날짜가 바뀔 때 비우고(ResponseCaches),
 * CacheWarmer가 명단 전원의 카드(7·14·30일)와 비시즌 홈의 명단 전원 조합을 미리 채워 둔다.
 */
@Service
@Transactional(readOnly = true)
public class MyPlayersService {

    private static final int MAX_IDS = 20;
    private static final Set<Integer> ALLOWED_DAYS = Set.of(7, 14, 30);
    private static final String REGULAR = SeasonType.REGULAR.stored();
    private static final List<String> STREAK_SEASON_TYPES = List.of(REGULAR, SeasonType.POSTSEASON.stored());
    /** 첫 경기로 보지 않는 경기 상태: 끝남, 연기, 취소 */
    private static final Set<GameStatus> NOT_UPCOMING = Set.of(GameStatus.FINAL, GameStatus.POSTPONED, GameStatus.CANCELED);
    /** 첫 경기를 찾을 때 이만큼 전에 시작한 경기까지 본다(진행 중인 첫 경기). 연장·우천 지연까지 넉넉히 */
    private static final Duration FIRST_GAME_LOOKBACK = Duration.ofHours(8);

    private final PlayerRepository players;
    private final AffiliationRepository affiliations;
    private final AppearanceRepository appearances;
    private final GameRepository games;
    private final GameLineAssembler gameLines;
    private final RosterProfiles profiles;
    private final DataMode dataMode;
    private final CurrentSeason currentSeason;
    private final PlayerMoveRepository moves;
    private final MinorGameLogRepository minorGameLogs;
    private final SeasonDatesRepository seasonDates;
    private final Clock clock;
    private final CacheManager cacheManager;
    private final LeagueEnvironments leagues;
    private final GameBuzzFinder buzz;

    public MyPlayersService(PlayerRepository players, AffiliationRepository affiliations,
                            AppearanceRepository appearances, GameRepository games, GameLineAssembler gameLines,
                            RosterProfiles profiles, DataMode dataMode,
                            CurrentSeason currentSeason, PlayerMoveRepository moves,
                            MinorGameLogRepository minorGameLogs, SeasonDatesRepository seasonDates, Clock clock,
                            CacheManager cacheManager, LeagueEnvironments leagues, GameBuzzFinder buzz) {
        this.players = players;
        this.affiliations = affiliations;
        this.appearances = appearances;
        this.games = games;
        this.gameLines = gameLines;
        this.profiles = profiles;
        this.dataMode = dataMode;
        this.currentSeason = currentSeason;
        this.moves = moves;
        this.minorGameLogs = minorGameLogs;
        this.seasonDates = seasonDates;
        this.clock = clock;
        this.cacheManager = cacheManager;
        this.leagues = leagues;
        this.buzz = buzz;
    }

    /**
     * 고른 선수들의 카드를 요청한 순서대로 모은다. 카드는 선수·기간마다 캐시한 것(card)을 쓰므로, 처음 보는 조합도
     * 미리 채워 둔 카드로 바로 답한다.
     *
     * @param ids  쉼표로 이은 선수 id. 겹치면 처음 것만 남기고, 1~20개여야 한다. 없는 id는 건너뛴다.
     * @param days 7, 14, 30 중 하나
     * @throws BadRequestException ids·days가 규칙에 맞지 않을 때(캐시하지 않는다)
     */
    @Cacheable(cacheNames = ResponseCaches.MY_CACHE, key = "#ids + '|' + #days")
    public MyPlayersResponse find(String ids, int days) {
        List<Long> requested = parseIds(ids);

        Instant now = clock.instant();
        LocalDate today = KoreanTime.kstDate(now);
        List<MyPlayersResponse.MyPlayer> result = new ArrayList<>();
        for (long id : requested) {
            result.addAll(card(id, days));
        }
        // 기간을 마지막으로 뛴 날까지 당긴 카드가 있는지(웹이 안내 한 줄을 띄운다). 카드가 실제로 보이는 기간으로 정한다
        // (마이너 카드는 마이너 기간, 부상자 명단 카드는 '다치기 전'이라 따로 적는다, 시즌 합계 카드는 기간이 없다).
        boolean anyFallback = result.stream().anyMatch(p -> p.basis() == MyPlayersResponse.Basis.LAST_PLAYED
                || (p.basis() == MyPlayersResponse.Basis.REHAB && p.isFallback()));
        return new MyPlayersResponse(dataMode.value(), true, currentSeason.current(),
                now.truncatedTo(ChronoUnit.SECONDS), days, today.minusDays(days - 1), today, anyFallback, result,
                buzz(result));
    }

    /** 카드 줄(games) 중 화제 문구가 붙는 경기. 마이너 경기 줄·포스트시즌 줄은 GameBuzzFinder가 걸러낸다 */
    private List<GameBuzz> buzz(List<MyPlayersResponse.MyPlayer> cards) {
        List<GameLine> lines = cards.stream().flatMap(card -> card.games().stream()).toList();
        List<Long> ids = cards.stream().map(card -> card.player().id()).distinct().toList();
        return buzz.find(players.findAllById(ids), lines);
    }

    /**
     * 선수 한 명의 카드(없는 선수면 빈 목록). 선수·기간마다 캐시한다(ResponseCaches.CARD_CACHE).
     * 데이터·날짜가 바뀌면 다른 응답 캐시와 함께 비우고(ResponseCaches), CacheWarmer가 명단 전원을 미리 채운다.
     * <p>
     * {@code @Cacheable} 대신 CacheManager를 직접 쓴다. find가 같은 클래스 안에서 이 메서드를 부르면 스프링 프록시를 거치지
     * 않아 {@code @Cacheable}이 걸리지 않는다.
     */
    public List<MyPlayersResponse.MyPlayer> card(long playerId, int days) {
        checkDays(days);
        Cache cache = cacheManager.getCache(ResponseCaches.CARD_CACHE);
        if (cache == null) {
            return compute(playerId, days);
        }
        return cache.get(playerId + "|" + days, () -> compute(playerId, days));
    }

    private static void checkDays(int days) {
        if (!ALLOWED_DAYS.contains(days)) {
            throw new BadRequestException("days must be 7, 14 or 30");
        }
    }

    /** 끝난 경기인지. 진행 중 경기의 중간 기록은 연속 기록·소식에 넣지 않는다 */
    private static boolean finished(Appearance appearance, Instant now) {
        return !appearance.getGame().getStartTimeUtc().isAfter(now) && appearance.getGame().isFinal();
    }

    /** 선수 한 명의 카드를 계산한다(캐시 없이). 없는 선수면 빈 목록 */
    private List<MyPlayersResponse.MyPlayer> compute(long playerId, int days) {
        Optional<RosterMember> found = member(playerId);
        if (found.isEmpty()) {
            return List.of();
        }
        RosterMember member = found.get();
        List<Long> ids = List.of(playerId);
        Instant now = clock.instant();
        LocalDate today = KoreanTime.kstDate(now);
        LocalDate usToday = LocalDate.ofInstant(now, MlbTime.US_EASTERN);
        int season = currentSeason.current();

        // 최근 폼 요약 재료: 이번 시즌 메이저 출전(정규+포스트, 오래된 것부터)·마이너 경기·이동 기록으로 상태를 정한다.
        // 끝난 경기만 본다(진행 중 경기의 중간 기록으로 연속 기록 소식이 사라지거나 미리 붙지 않게, 출전 줄과 같은 기준).
        List<Appearance> majorSeason = oldestFirst(appearances.findSeason(ids, season, STREAK_SEASON_TYPES).stream()
                .filter(a -> finished(a, now))
                .toList());
        List<MinorGameLog> minorSeason = minorGameLogs.findSeason(ids, season).stream()
                .filter(g -> !g.getGameDate().isAfter(usToday))
                .toList();
        SeasonSpan span = seasonSpan(season);
        boolean seasonEnded = usToday.isAfter(span.end());
        Team major = member.majorTeam();
        // 정규시즌이 끝난 뒤에만 본다: 메이저 팀이 아직 경기하면(포스트시즌) 본인 경기가 며칠 없어도 시즌 끝이 아니다.
        boolean playing = seasonEnded && major != null && teamStillPlaying(major.getMlbTeamId(), now);
        CardStatuses.Resolved resolved = resolveStatus(member.player(), majorSeason, minorSeason,
                new CardStatuses.Today(usToday, span.start(), seasonEnded, playing));
        resolved = withLastSeasonGame(resolved, ids, season, now);

        // 메이저 부상자 명단이면 이번 시즌 마지막 출전까지로 당긴다(다치기 전 기록).
        Period range;
        if (kindOf(resolved) == CardStatus.Kind.IL && !majorSeason.isEmpty()) {
            LocalDate end = KoreanTime.kstDate(majorSeason.getLast().getGame().getStartTimeUtc());
            range = new Period(end.minusDays(days - 1), end, true);
        } else {
            range = period(member, new Period(today.minusDays(days - 1), today, false), days, season, now);
        }

        // 최신 경기부터 정렬돼 온다.
        List<GameLine> lines = gameLines.lines(List.of(member), range.from(), range.to());
        // 기간 합계는 경기 한 줄과 같은 기록(기간 안에 뛴 경기)으로 센다.
        // 시범경기는 빼고 센다(시즌 비교 값과 기준을 맞춘다).
        List<Appearance> periodGames = appearances.findWithGameBetween(ids, range.from(), range.to()).stream()
                .filter(a -> STREAK_SEASON_TYPES.contains(a.getGame().getSeasonType()))
                .toList();
        // 연속 기록·시즌 비교는 카드 기간이 속한 시즌 기록으로 센다.
        // 개막 직후 지난 시즌 끝으로 당긴 카드는 지난 시즌과 비교한다(새 시즌은 아직 기록이 없다).
        List<Appearance> cardSeason = oldestFirst(appearances.findSeason(ids,
                currentSeason.seasonAt(range.to().minusMillis(1)), STREAK_SEASON_TYPES));

        Card card = new Card(member, range, resolved, majorSeason, minorSeason, lines, periodGames, cardSeason);
        return List.of(myPlayer(card, today, usToday, days, season, now));
    }

    /** 카드 한 장의 기간(한국 날짜 [fromKst, toKst]). fallback: 최근 기간에 경기가 없어 마지막으로 뛴 날까지로 당겼다 */
    record Period(LocalDate fromKst, LocalDate toKst, boolean fallback) {

        Instant from() {
            return KoreanTime.startOfKstDay(fromKst);
        }

        Instant to() {
            return KoreanTime.startOfKstDay(toKst.plusDays(1));
        }
    }

    /** 선수의 기간(periodOf). 본인 마지막 출전일과 메이저 구단의 마지막 끝난 경기일을 읽는다 */
    private Period period(RosterMember member, Period recent, int days, int season, Instant now) {
        LocalDate ownLast = appearances.findLastStartTimes(List.of(member.player().getId()), now).stream()
                .findFirst()
                .map(s -> KoreanTime.kstDate(s.startTimeUtc()))
                .orElse(null);
        Team major = member.majorTeam();
        LocalDate teamLast = major == null ? null
                : games.findLastFinalStartTime(List.of(major.getMlbTeamId()), now).map(KoreanTime::kstDate).orElse(null);
        return periodOf(recent, days, season, teamLast, ownLast);
    }

    /**
     * 선수 한 명의 기간.
     * <ul>
     *   <li>최근 기간에 구단 경기(teamLast, 메이저에 있을 때만)나 본인 출전(ownLast)이 있으면 최근 기간 그대로.
     *       시즌 중 부상·벤치로 빠진 선수는 여기 걸려서 결장 줄이 그대로 보인다.</li>
     *   <li>없으면 본인이 마지막으로 뛴 날까지 days일. 뛴 적이 없으면 구단 마지막 경기일까지, 그것도 없으면 최근 기간.</li>
     * </ul>
     * 지난 시즌보다 오래된 출전과 구단 경기(영상 목록용으로 받은 시즌)는 없는 것으로 본다(이슈 #594).
     *
     * @param season   이번 시즌
     * @param teamLast 메이저 구단의 마지막 끝난 경기일(마이너에 있거나 없으면 null)
     * @param ownLast  본인이 마지막으로 뛴 날(없으면 null)
     */
    static Period periodOf(Period recent, int days, int season, LocalDate teamLast, LocalDate ownLast) {
        if (tooOld(ownLast, season) || tooOld(teamLast, season)) {
            return periodOf(recent, days, season, tooOld(teamLast, season) ? null : teamLast,
                    tooOld(ownLast, season) ? null : ownLast);
        }
        boolean active = onOrAfter(teamLast, recent.fromKst()) || onOrAfter(ownLast, recent.fromKst());
        LocalDate end = ownLast != null ? ownLast : teamLast;
        if (active || end == null) {
            return recent;
        }
        return new Period(end.minusDays(days - 1), end, true);
    }

    private static boolean tooOld(LocalDate day, int season) {
        return day != null && day.getYear() < season - 1;
    }

    private static boolean onOrAfter(LocalDate date, LocalDate from) {
        return date != null && !date.isBefore(from);
    }

    /** "1, 2,5" → [1, 2, 5]. 빈 칸(끝의 쉼표 등)은 건너뛴다. */
    static List<Long> parseIds(String ids) {
        Set<Long> unique = new LinkedHashSet<>();
        for (String token : ids.split(",")) {
            String trimmed = token.trim();
            if (trimmed.isEmpty()) {
                continue;
            }
            try {
                unique.add(Long.parseLong(trimmed));
            } catch (NumberFormatException e) {
                throw new BadRequestException("ids must be numbers");
            }
        }
        if (unique.isEmpty() || unique.size() > MAX_IDS) {
            throw new BadRequestException("ids must have 1 to " + MAX_IDS + " player ids");
        }
        return List.copyOf(unique);
    }

    /** 선수와 소속(지금 소속, 소속이 끝났으면 마지막 소속, 없으면 null). 없는 선수면 빈 값 */
    private Optional<RosterMember> member(long playerId) {
        return players.findById(playerId)
                .map(player -> RosterMember.of(player, affiliations.findByPlayer(player).orElse(null)));
    }

    /**
     * 카드 한 장의 재료. 메이저 출전 목록이 셋이라 무엇이 다른지 여기 적어 둔다.
     *
     * @param majorSeason 이번 시즌 끝난 메이저 출전(정규+포스트, 오래된 것부터). 상태·한 줄 소식·시즌 합계용
     * @param minorSeason 이번 시즌 마이너 경기(오늘 미국 날짜까지)
     * @param lines       카드 기간 안 경기 한 줄 기록(결장·경기 전 포함, 최신순)
     * @param periodGames 카드 기간 안 메이저 출전(정규+포스트, 시범경기 뺌). 기간 합계·wRC+·ERA+용
     * @param cardSeason  카드 기간이 속한 시즌의 메이저 출전(정규+포스트, 진행 중 경기 포함, 오래된 것부터). 연속 기록(끝난 경기만)·시즌 비교용.
     *                    개막 직후 지난 시즌 끝으로 당긴 카드는 지난 시즌이라 majorSeason과 다를 수 있다
     */
    private record Card(RosterMember member, Period range, CardStatuses.Resolved resolved, List<Appearance> majorSeason,
                        List<MinorGameLog> minorSeason, List<GameLine> lines, List<Appearance> periodGames,
                        List<Appearance> cardSeason) {

        CardStatus.Kind kind() {
            return kindOf(resolved);
        }
    }

    private MyPlayersResponse.MyPlayer myPlayer(Card card, LocalDate today, LocalDate usToday, int days, int season,
                                                Instant now) {
        RosterMember member = card.member();
        Player player = member.player();
        Period range = card.range();
        CardStatus status = card.resolved().status();
        List<GameLine> lines = card.lines();
        List<Appearance> period = card.periodGames();
        // 사진과 사진 속 유니폼 팀은 선수 머리와 마이너·재활 경기 줄이 같이 쓴다(한 번에 바뀐다)
        String photoUrl = profiles.photoUrl(player);
        String photoTeam = profiles.photoTeamAbbr(player, member.team());
        PlayerSummary summary = PlayerSummary.of(player, photoUrl, member.team(), today,
                profiles.returnedKo(player), photoTeam);
        boolean pitcher = player.role() == Role.PITCHER;
        List<Appearance> regular = card.cardSeason().stream()
                .filter(a -> REGULAR.equals(a.getGame().getSeasonType()))
                .toList();
        // 연속 기록은 한 줄 소식('5경기 연속 안타')과 같은 규칙, 같은 경기(끝난 경기)로 센다. 마이너 카드는 아래에서 마이너 경기로 센다
        int streak = FormFacts.streak(card.cardSeason().stream()
                .filter(a -> finished(a, now))
                .map(MinorRecords::stat)
                .toList(), pitcher);
        // 기간 wRC+·ERA+의 기준은 카드 기간이 속한 시즌의 메이저 리그 평균이다(마이너·재활 기록은 MinorRecords가 따로 만들고 값이 없다)
        LeagueEnv league = leagues.get(currentSeason.seasonAt(range.to().minusMillis(1)),
                LeagueEnv.MLB);
        PeriodHitting hitting = pitcher ? null : hitting(member, period, regular, league);
        PeriodPitching pitching = pitcher ? pitching(member, period, regular, league) : null;
        // 시즌 중 홈 층 줄의 최근 폼(이슈 #570). 카드 기간·상태와 상관없이 이번 시즌 경기 전체로 낸다
        Function<String, @Nullable LeagueEnv> formLeagues = formLeagues(card.minorSeason(), season);
        RecentForm form = pitcher ? null : recentForm(card.majorSeason(), card.minorSeason(), formLeagues);
        // 투수의 최근 폼(이슈 #592). 타자 form과 같은 자리에 쓴다
        PitchingForm pitchingForm = pitcher ? pitchingForm(card.majorSeason(), card.minorSeason(), formLeagues) : null;
        List<GameStat> majorStats = card.majorSeason().stream().map(MinorRecords::stat).toList();
        List<GameStat> minorStats = card.minorSeason().stream().map(MinorRecords::stat).toList();
        CardStatus.Kind kind = card.kind();

        // FA·시즌 끝·KBO 복귀: 기간 대신 시즌 합계와 시즌 최장 연속 기록
        if (kind != null && kind.showsSeasonTotals()) {
            List<Appearance> majorRegular = card.majorSeason().stream()
                    .filter(a -> REGULAR.equals(a.getGame().getSeasonType()))
                    .toList();
            List<GameStat> majorRegularStats = majorRegular.stream().map(MinorRecords::stat).toList();
            return new MyPlayersResponse.MyPlayer(summary, range.fromKst(), range.toKst(), range.fallback(), hitting,
                    pitching, streak, lines, status, null,
                    FormFacts.seasonBest(List.of(majorRegularStats, minorStats), pitcher),
                    MyPlayersResponse.Basis.SEASON, null, seasonTotals(player, season, majorRegular, card.minorSeason()), null, form,
                    pitchingForm);
        }

        // 마이너(부상자 명단·출장 정지·지명 할당 포함): 큰 숫자·막대를 마이너 기록으로
        if (inMinors(card, player)) {
            List<MinorGameLog> minor = card.minorSeason();
            // 연속 기록도 소식과 같은 마이너 경기로 센다(큰 숫자·막대와 같은 기록)
            int minorStreak = FormFacts.streak(minorStats, pitcher);
            // 지금 단계 기간의 경기. 마이너 경기 숫자의 날짜는 공식 날짜라 since(minorStats, ...)와 같은 경기다
            LocalDate stintStart = card.resolved().stintStart();
            List<MinorGameLog> stintGames = stintStart == null ? minor
                    : minor.stream().filter(g -> !g.getGameDate().isBefore(stintStart)).toList();
            List<GameStat> stint = stintGames.stream().map(MinorRecords::stat).toList();
            // 새 팀으로 옮긴 뒤 아직 경기가 없으면 예전 팀 기록을 보이지 않는다(카드: "OOO 합류, 아직 경기 없음").
            boolean joinedNoGames = kind == CardStatus.Kind.MINORS && stintStart != null && stint.isEmpty();
            // 이름표 단계는 숫자와 같은 범위로: 소식·최근 경기는 지금 기간 경기라 그 기간의 단계(섞였으면 "마이너 ").
            // 지금 기간을 모르거나 그 뒤 경기가 없으면 시즌 전체로 정한다.
            String prefix = MinorRecords.levelKo(stintGames.isEmpty() ? minor : stintGames) + " ";
            CardFact fact = joinedNoGames ? null
                    : FormFacts.fact(minorStats, stint, prefix, card.resolved().start(), pitcher);
            MinorWindow window = joinedNoGames ? null : minorWindow(minor, today, days);
            if (window == null) {
                return new MyPlayersResponse.MyPlayer(summary, range.fromKst(), range.toKst(), range.fallback(), null,
                        null, minorStreak, List.of(), status, null, fact, MyPlayersResponse.Basis.NONE, null, null, null, form,
                        pitchingForm);
            }
            // 마이너 부상자 명단은 오른 날을 믿기 어려워(배지에도 날수를 붙이지 않는다) "다치기 전"이라 하지 않는다.
            MyPlayersResponse.Basis basis = window.fallback() ? MyPlayersResponse.Basis.LAST_PLAYED
                    : MyPlayersResponse.Basis.RECENT;
            return new MyPlayersResponse.MyPlayer(summary, window.fromKst(), window.toKst(), window.fallback(),
                    pitcher ? null : MinorRecords.hitting(window.games(), minor, minorLeague(window.games())),
                    pitcher ? MinorRecords.pitching(window.games(), minor, minorLeague(window.games())) : null,
                    minorStreak, MinorRecords.lines(player, photoUrl, photoTeam, window.games()), status, null, fact, basis,
                    window.games().getLast().getLevel(), null, null, form, pitchingForm);
        }

        // 메이저(부상자 명단 포함)
        List<GameStat> stint = since(majorStats, card.resolved().stintStart());
        CardFact fact = FormFacts.fact(majorStats, stint, "", card.resolved().start(), pitcher);
        boolean injured = kind == CardStatus.Kind.IL;
        // 부상자 명단에 오른 뒤 마이너 재활 경기를 뛰었으면 재활 경기를 보여 준다(기획 4-1). 팀·단계는 마지막 재활 경기다.
        MinorWindow rehab = injured ? rehabWindow(card.minorSeason(), status.since(), today, days) : null;
        if (rehab != null) {
            MinorGameLog last = rehab.games().getLast();
            CardStatus withTeam = new CardStatus(status.kind(), status.since(),
                    status.days(), last.getLevel(), last.getTeamName(), status.lastGameDate(), status.lastGameLevel());
            // 재활 경기는 단계도 몸 상태도 달라 시즌 기록과 견주지 않는다(시즌 비교 값 없음).
            // 한 줄 소식도 없다: 다치기 전 메이저 소식('9경기 연속 무안타')을 재활 숫자 옆에 두면 지금 일처럼 읽힌다.
            return new MyPlayersResponse.MyPlayer(summary, rehab.fromKst(), rehab.toKst(), rehab.fallback(),
                    pitcher ? null : MinorRecords.hitting(rehab.games(), List.of(), minorLeague(rehab.games())),
                    pitcher ? MinorRecords.pitching(rehab.games(), List.of(), minorLeague(rehab.games())) : null, streak,
                    MinorRecords.lines(player, photoUrl, photoTeam, rehab.games()), withTeam, null, null,
                    MyPlayersResponse.Basis.REHAB, last.getLevel(), null, null, form, pitchingForm);
        }
        MyPlayersResponse.Basis basis = injured
                ? (card.majorSeason().isEmpty() ? MyPlayersResponse.Basis.NONE : MyPlayersResponse.Basis.BEFORE_INJURY)
                : range.fallback() ? MyPlayersResponse.Basis.LAST_PLAYED : MyPlayersResponse.Basis.RECENT;
        CardPlay play = null;
        TeamSection.NextGame firstGame = null;
        if (status == null || kind == CardStatus.Kind.RETURNED || kind == CardStatus.Kind.CALLED_UP) {
            play = pitcher ? FormFacts.pitcherPlay(majorStats, usToday)
                    : FormFacts.hitterPlay(teamGames(member, card.resolved().stintStart(), now), card.resolved().start());
            // 카드 기간이 지난 시즌으로 당겨졌으면(이번 시즌에 본인 경기도 팀의 끝난 경기도 아직 없다) 카드 줄(games)은 지난 시즌
            // 마지막 경기들이라 이번 시즌 첫 경기를 함께 준다. 팀 개막전에 나오지 않은 선수는 기간이 당겨지지 않아(이번 시즌 결장 줄)
            // 첫 경기를 주지 않는다
            if (range.fallback() && currentSeason.seasonAt(range.to().minusMillis(1)) < season
                    && card.majorSeason().isEmpty() && card.minorSeason().isEmpty()) {
                firstGame = firstGame(member, season, now);
            }
        }
        return new MyPlayersResponse.MyPlayer(summary, range.fromKst(), range.toKst(), range.fallback(), hitting,
                pitching, streak, lines, status, play, fact, basis, "MLB", null, firstGame, form, pitchingForm);
    }

    /**
     * 타자의 최근 폼(RecentForm). 이번 시즌 끝난 메이저 출전(정규+포스트)과 마이너 경기(재활 포함)를 날짜순으로 이어 본다.
     * 메이저는 카드 기간 wRC+와 같은 그 시즌 메이저 평균(못 받았으면 카드처럼 표준값), 마이너는 그 단계 평균과 견준다
     * (평균을 못 받은 마이너 단계는 견주지 않는다. 마이너는 리그 환경이 메이저 표준값과 달라서다)
     */
    private static @Nullable RecentForm recentForm(List<Appearance> majorSeason, List<MinorGameLog> minorSeason,
            Function<String, @Nullable LeagueEnv> envs) {
        List<RecentForm.Game> games = new ArrayList<>();
        for (Appearance a : majorSeason) {
            games.add(new RecentForm.Game(LocalDate.ofInstant(a.getGame().getStartTimeUtc(), MlbTime.US_EASTERN),
                    LeagueEnv.MLB, a.getBatting()));
        }
        sortedMinor(minorSeason).forEach(g -> games.add(new RecentForm.Game(g.getGameDate(), g.getLevel(), g.getBatting())));
        return RecentForm.of(games, envs);
    }

    /** 투수의 최근 폼(PitchingForm). 경기와 리그 평균은 타자 recentForm과 같게 고른다 */
    private static @Nullable PitchingForm pitchingForm(List<Appearance> majorSeason, List<MinorGameLog> minorSeason,
            Function<String, @Nullable LeagueEnv> envs) {
        List<PitchingForm.Game> games = new ArrayList<>();
        for (Appearance a : majorSeason) {
            games.add(new PitchingForm.Game(LocalDate.ofInstant(a.getGame().getStartTimeUtc(), MlbTime.US_EASTERN),
                    LeagueEnv.MLB, a.getPitching()));
        }
        sortedMinor(minorSeason)
                .forEach(g -> games.add(new PitchingForm.Game(g.getGameDate(), g.getLevel(), g.getPitching())));
        return PitchingForm.of(games, envs);
    }

    private static List<MinorGameLog> sortedMinor(List<MinorGameLog> minorSeason) {
        return minorSeason.stream()
                .sorted(Comparator.comparing(MinorGameLog::getGameDate).thenComparingLong(MinorGameLog::getGamePk))
                .toList();
    }

    /**
     * 최근 폼이 견줄 단계별 리그 평균. 단계마다 한 번만 읽는다(10경기 창마다 읽으면 카드 한 장에 같은 조회가 스무 번 나간다).
     * 메이저는 못 받았으면 표준값, 평균을 못 받은 마이너 단계는 null(그 단계가 든 창은 점을 뺀다)
     */
    private Function<String, @Nullable LeagueEnv> formLeagues(List<MinorGameLog> minorSeason, int season) {
        Map<String, LeagueEnv> envs = new HashMap<>();
        envs.put(LeagueEnv.MLB, leagues.get(season, LeagueEnv.MLB));
        minorSeason.stream().map(MinorGameLog::getLevel).distinct()
                .filter(level -> level != null && LeagueEnv.SPORT_IDS.containsKey(level))
                .forEach(level -> {
                    LeagueEnv env = leagues.get(season, level);
                    if (env != LeagueEnv.STANDARD) {
                        envs.put(level, env);
                    }
                });
        return envs::get;
    }

    /** 마이너 기록으로 카드를 채울지: 마이너 상태이거나, 출장 정지·지명 할당인데 지금 단계가 마이너 */
    private static boolean inMinors(Card card, Player player) {
        CardStatus.Kind kind = card.kind();
        return kind == CardStatus.Kind.MINORS || kind == CardStatus.Kind.MINORS_IL
                || ((kind == CardStatus.Kind.SUSPENDED || kind == CardStatus.Kind.DFA) && player.getLevel() == Level.MINORS);
    }

    private CardStatuses.Resolved resolveStatus(Player player, List<Appearance> majorSeason,
                                                List<MinorGameLog> minorSeason, CardStatuses.Today today) {
        CardStatuses.LastGame lastGame = lastGame(majorSeason, minorSeason);
        MinorGameLog lastLog = minorSeason.isEmpty() ? null : minorSeason.getLast();
        // 마이너 팀 이름은 선수 정보의 지금 팀(마이너면)을 먼저 믿는다(새 팀으로 옮긴 뒤 아직 경기가 없을 수 있다).
        // 아니면 마지막 마이너 경기의 팀이다. 둘 다 없을 때 선수 정보의 팀 이름으로 대신하는 것은 CardStatuses.resolve 한 곳에서 한다
        String teamName = player.getLevel() == Level.MINORS && player.getLevelTeamName() != null
                ? player.getLevelTeamName()
                : lastLog == null ? null : lastLog.getTeamName();
        // 단계는 지금 팀에서 뛴 마지막 경기로 정한다. 새 팀에서 아직 안 뛰었으면 단계를 모른다(배지는 '마이너'만).
        // 대신하기 전 팀 이름과 견준다(마이너 경기가 없으면 lastLog가 없어 어차피 단계를 모른다)
        String level = lastLog != null && Objects.equals(lastLog.getTeamName(), teamName) ? lastLog.getLevel() : null;
        return CardStatuses.resolve(player, profiles.returnedKo(player), moves.findNewestFirst(player.getId()), lastGame,
                new CardStatuses.MinorSpot(level, teamName), today);
    }

    /**
     * FA·국내 복귀 선수가 이번 시즌 경기가 없으면 마지막 경기(lastGameDate·lastGameLevel)를 지난 시즌 마지막 경기로 채운다(이슈 #588).
     * 마지막 경기는 이번 시즌 경기로만 정해서, 새 시즌이 되면 지난 시즌에 뛴 선수도 '경기 없음'으로 보였다.
     * 지난 시즌에도 경기가 없으면 그대로 둔다. 상태(FA 등)는 이번 시즌 경기로 정한 그대로다(지난 시즌 경기로 다시 정하지 않는다)
     */
    private CardStatuses.Resolved withLastSeasonGame(CardStatuses.Resolved resolved, List<Long> ids, int season,
                                                     Instant now) {
        CardStatus status = resolved.status();
        if (status == null || status.lastGameDate() != null
                || (status.kind() != CardStatus.Kind.FA && status.kind() != CardStatus.Kind.KBO)) {
            return resolved;
        }
        List<Appearance> major = oldestFirst(appearances.findSeason(ids, season - 1, STREAK_SEASON_TYPES).stream()
                .filter(a -> finished(a, now))
                .toList());
        CardStatuses.LastGame last = lastGame(major, minorGameLogs.findSeason(ids, season - 1));
        if (last == null) {
            return resolved;
        }
        CardStatus filled = new CardStatus(status.kind(), status.since(), status.days(), status.level(),
                status.teamName(), last.kstDate(), last.level());
        return new CardStatuses.Resolved(filled, resolved.stintStart(), resolved.start());
    }

    /**
     * 본인 마지막 경기: 메이저·마이너 중 늦게 시작한 경기(같은 시각이면 메이저). 경기가 없으면 null.
     * 응답 lastGameDate는 그 경기 시작 시각의 한국 날짜다(이슈 #183). 선수 화면 경기 달력(웹은 startTimeKst의 날짜로 칸을
     * 정한다)과 같은 경기가 같은 날짜가 되게, 시각도 달력과 같은 값을 쓴다: 메이저는 경기 시작 시각, 마이너는
     * MinorRecords.startTimeKst(일정에서 받은 시작 시각).
     * 시작 시각을 모르는 경기: 메이저는 MLB가 시각을 정하지 않은 경기 전 경기(game.start_time_tbd)가 있지만, 그 시각도 공식 날짜
     * 다음 날 12:00으로 어림해 저장하고(Game.assumedStartTime) 여기서는 끝난 출전만 다루므로 상관없다. 마이너 일정을 아직 받지
     * 못한 경기(공식 날짜만 있음)는 달력처럼 공식 날짜 다음 날로 본다(MinorRecords.startTimeKst의 어림, 근거도 거기에).
     * 미국 경기는 동부 시각 오전 11시(겨울 10시)부터 시작하면 한국 날짜로 다음 날이다. 운영 데이터(11-18, 명단 6명의 이번
     * 시즌 메이저 출전 328경기와 마이너 266경기, 마이너도 모두 시작 시각을 받아 두었다)에서 한국 날짜가 미국 동부 날짜 다음
     * 날이 아닌 경기는 없었다. 그래서 지금 보이는 마지막 경기 날짜는 모두 하루씩 늦어진다(예: 김하성 10월 6일 → 10월 7일).
     * 시즌 끝 판단에 쓰는 미국 날짜(usDate)는 지금처럼 메이저는 시작 시각의 미국 동부 날짜, 마이너는 공식 날짜다.
     *
     * @param majorOldestFirst 이번 시즌 메이저 출전(오래된 경기부터)
     * @param minorSeason      이번 시즌 마이너 경기
     */
    static CardStatuses.LastGame lastGame(List<Appearance> majorOldestFirst, List<MinorGameLog> minorSeason) {
        Appearance major = majorOldestFirst.isEmpty() ? null : majorOldestFirst.getLast();
        MinorGameLog minor = minorSeason.stream()
                .max(Comparator.comparing(MinorRecords::startTimeKst).thenComparing(MinorGameLog::getGamePk))
                .orElse(null);
        Instant majorStart = major == null ? null : major.getGame().getStartTimeUtc();
        if (minor != null && (majorStart == null || MinorRecords.startTimeKst(minor).toInstant().isAfter(majorStart))) {
            return new CardStatuses.LastGame(minor.getGameDate(), MinorRecords.kstDate(minor), minor.getLevel());
        }
        if (majorStart != null) {
            return new CardStatuses.LastGame(LocalDate.ofInstant(majorStart, MlbTime.US_EASTERN),
                    KoreanTime.kstDate(majorStart), "MLB");
        }
        return null;
    }

    /** 이번 시즌 정규시즌 개막일·마지막 날(미국 날짜) */
    private record SeasonSpan(LocalDate start, LocalDate end) {
    }

    /** 시즌 날짜를 아직 못 받았으면 3월 1일 ~ 9월 30일로 본다. */
    private SeasonSpan seasonSpan(int season) {
        Optional<SeasonDates> dates = seasonDates.findById(season);
        LocalDate start = dates.map(SeasonDates::getRegularSeasonStart).orElse(LocalDate.of(season, 3, 1));
        LocalDate end = dates.map(SeasonDates::getRegularSeasonEnd).orElse(LocalDate.of(season, 9, 30));
        return new SeasonSpan(start, end);
    }

    /**
     * 이번 시즌 첫 경기: 메이저 팀의 이번 시즌 경기 중 끝나지도 연기·취소되지도 않은 가장 이른 경기(없으면 null).
     * 진행 중인 경기도 넣는다(FIRST_GAME_LOOKBACK 안에 시작한 경기). 첫 경기가 진행 중일 때 다음 날 경기를 '첫 경기'로 보이지 않게.
     * 선수 화면 팀 칸의 다음 경기(TeamSectionFinder)는 지금 뒤에 시작하는 경기만 본다. 거기는 진행 중 경기를 최근 경기 줄이 보인다
     */
    private TeamSection.@Nullable NextGame firstGame(RosterMember member, int season, Instant now) {
        Team major = member.majorTeam();
        if (major == null) {
            return null;
        }
        long teamId = major.getMlbTeamId();
        // 이번 시즌 경기만 본다(시즌은 한 해 안에 끝난다)
        Instant seasonEnd = KoreanTime.startOfKstDay(LocalDate.of(season + 1, 1, 1));
        return games.findTeamGamesBetween(List.of(teamId), now.minus(FIRST_GAME_LOOKBACK), seasonEnd)
                .stream()
                .filter(g -> g.getSeason() == season && !NOT_UPCOMING.contains(g.status()))
                .min(Comparator.comparing(Game::getStartTimeUtc).thenComparing(Game::getGamePk))
                .map(g -> TeamSection.NextGame.of(g, teamId))
                .orElse(null);
    }

    /** 메이저 팀이 아직 경기하는지: 최근 3일 안에 경기했거나 앞으로 2주 안에 경기가 잡혀 있다(포스트시즌 등). */
    private boolean teamStillPlaying(long teamId, Instant now) {
        return games.findTeamGamesBetween(List.of(teamId),
                        now.minus(CardStatuses.SEASON_OVER_AFTER_DAYS, ChronoUnit.DAYS), now.plus(14, ChronoUnit.DAYS))
                .stream()
                .anyMatch(game -> game.status() != GameStatus.CANCELED);
    }

    /** 부상자 명단에 오른 날(since, 미국 날짜)부터 뛴 마이너 재활 경기의 기간. 재활 경기가 없으면 null */
    private static MinorWindow rehabWindow(List<MinorGameLog> minor, LocalDate since, LocalDate today, int days) {
        if (since == null) {
            return null;
        }
        return minorWindow(minor.stream().filter(g -> !g.getGameDate().isBefore(since)).toList(), today, days);
    }

    /** 상태 종류(평소대로 뛰고 있으면 null) */
    private static CardStatus.Kind kindOf(CardStatuses.Resolved resolved) {
        return resolved.status() == null ? null : resolved.status().kind();
    }

    /** since(미국 날짜) 뒤 경기만. since가 없으면 그대로 */
    private static List<GameStat> since(List<GameStat> games, LocalDate since) {
        return since == null ? games : games.stream().filter(g -> !g.date().isBefore(since)).toList();
    }

    /**
     * 출전 줄에 쓸 팀의 끝난 경기(오래된 것부터 최근 10개). 지금 단계 기간이 시작된 날(stintStart, 미국 날짜) 뒤,
     * 그리고 최근 30일 안에서만 본다(부상자 명단·마이너에 있던 동안의 팀 경기를 결장으로 세지 않게).
     * 복귀·콜업 뒤면 그날부터 팀 경기를 모두 센다(콜업 당일처럼 그 팀에서 처음 뛰기 전 경기도 결장).
     * 그 밖에는 경기 줄처럼 그 팀에서 처음 뛴 날부터 센다(트레이드로 온 선수의 새 팀 예전 경기를 결장으로 세지 않게).
     */
    private List<GameLine> teamGames(RosterMember member, LocalDate stintStart, Instant now) {
        Instant from = now.minus(30, ChronoUnit.DAYS);
        Team team = member.majorTeam();
        List<GameLine> lines;
        if (stintStart != null && team != null) {
            Instant start = stintStart.atStartOfDay(MlbTime.US_EASTERN).toInstant();
            if (start.isAfter(from)) {
                from = start;
            }
            lines = gameLines.teamLines(member.player(), team, from, now);
        } else {
            lines = gameLines.lines(List.of(member), from, now);
        }
        List<GameLine> finals = lines.stream()
                .filter(line -> GameStatus.of(line.gameStatus()) == GameStatus.FINAL)
                .toList();
        return finals.subList(0, Math.min(FormFacts.RECENT_GAMES, finals.size())).reversed();
    }

    /**
     * 마이너 기간: 오늘까지 days일(한국 날짜), 그 안에 경기가 없으면 마지막 마이너 경기까지 days일. 경기가 없으면 null.
     * 경기의 한국 날짜는 선수 화면 달력과 같은 MinorRecords.kstDate다(이슈 #183)
     */
    private record MinorWindow(LocalDate fromKst, LocalDate toKst, boolean fallback, List<MinorGameLog> games) {
    }

    private static MinorWindow minorWindow(List<MinorGameLog> season, LocalDate today, int days) {
        if (season.isEmpty()) {
            return null;
        }
        LocalDate from = today.minusDays(days - 1);
        List<MinorGameLog> recent = within(season, from, today);
        if (!recent.isEmpty()) {
            return new MinorWindow(from, today, false, recent);
        }
        // 목록은 공식 날짜 순이라, 한국 날짜가 가장 늦은 경기를 따로 찾는다(시작 시각으로 정하므로 순서가 다를 수 있다)
        LocalDate end = season.stream().map(MinorRecords::kstDate).max(Comparator.naturalOrder()).orElseThrow();
        return new MinorWindow(end.minusDays(days - 1), end, true, within(season, end.minusDays(days - 1), end));
    }

    private static List<MinorGameLog> within(List<MinorGameLog> games, LocalDate from, LocalDate to) {
        return games.stream()
                .filter(g -> !MinorRecords.kstDate(g).isBefore(from) && !MinorRecords.kstDate(g).isAfter(to))
                .toList();
    }

    /** 시즌 합계. 메이저 20경기 이상이거나 메이저가 더 많으면 메이저를 크게 보인다. */
    private static MyPlayersResponse.SeasonTotals seasonTotals(Player player, int season, List<Appearance> majorRegular,
                                                               List<MinorGameLog> minor) {
        LevelTotals majors = MinorRecords.majors(player, majorRegular);
        LevelTotals minors = MinorRecords.minors(player, minor);
        int majorGames = majors == null ? 0 : majors.games();
        int minorGames = minors == null ? 0 : minors.games();
        String primary = majorGames == 0 && minorGames == 0 ? null
                : majorGames > 0 && (majorGames >= 20 || majorGames >= minorGames) ? "MLB" : "MINORS";
        return new MyPlayersResponse.SeasonTotals(season, primary, majors, minors);
    }

    /** 경기 시작 순(오래된 것부터) */
    private static List<Appearance> oldestFirst(List<Appearance> appearances) {
        return appearances.stream()
                .sorted(Comparator.comparing(a -> a.getGame().getStartTimeUtc()))
                .toList();
    }

    /** 마이너 기간의 단계 약어 → 그 시즌 그 단계 리그 평균(모르는 단계는 null). 시즌은 기간 경기의 공식 날짜 연도다 */
    private java.util.function.Function<String, LeagueEnv> minorLeague(List<MinorGameLog> games) {
        int season = games.getLast().getGameDate().getYear();
        // 평균을 못 받아 표준값(메이저 기준)으로 떨어진 단계는 견주지 않는다(지어내지 않는다)
        return level -> {
            if (!LeagueEnv.SPORT_IDS.containsKey(level)) {
                return null;
            }
            LeagueEnv env = leagues.get(season, level);
            return env == LeagueEnv.STANDARD ? null : env;
        };
    }

    private static String plusLevel(Double value) {
        return value == null ? null : LeagueEnv.MLB;
    }

    private static PeriodHitting hitting(RosterMember member, List<Appearance> period,
                                                           List<Appearance> regular, LeagueEnv league) {
        // 기간 합계에는 마이너 경기 수를 쓰지 않는다(0).
        HitterSeason total = SeasonStats.hitter(member.player(), null, null, member.team(), period, 0);
        HitterSeason seasonTotal = SeasonStats.hitter(member.player(), null, null, member.team(), regular, 0);
        Double wrcPlus = PeriodRates.wrcPlus(period, league);
        return new PeriodHitting(total.games(), total.atBats(), total.hits(), total.homeRuns(),
                total.rbi(), total.walks(), total.stolenBases(), total.avg(), seasonTotal.avg(),
                wrcPlus, plusLevel(wrcPlus), false);
    }

    private static PeriodPitching pitching(RosterMember member, List<Appearance> period,
                                                             List<Appearance> regular, LeagueEnv league) {
        PitcherSeason total = SeasonStats.pitcher(member.player(), null, null, member.team(), period, 0);
        PitcherSeason seasonTotal = SeasonStats.pitcher(member.player(), null, null, member.team(), regular, 0);
        Double eraPlus = PeriodRates.eraPlus(period, league);
        return new PeriodPitching(total.games(), total.outs(), total.inningsText(),
                SeasonStats.earnedRuns(period), total.era(), total.strikeouts(), total.wins(), total.losses(),
                total.saves(), seasonTotal.era(), eraPlus, plusLevel(eraPlus), false);
    }
}
