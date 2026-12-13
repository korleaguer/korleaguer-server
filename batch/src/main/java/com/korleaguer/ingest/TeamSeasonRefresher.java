package com.korleaguer.ingest;

import com.korleaguer.client.MlbApiException;
import com.korleaguer.client.MlbBlockedException;
import com.korleaguer.client.MlbClient;
import com.korleaguer.config.CurrentSeason;
import com.korleaguer.domain.Affiliation;
import com.korleaguer.domain.AffiliationRepository;
import com.korleaguer.domain.GameRepository;
import com.korleaguer.domain.MlbAsk;
import com.korleaguer.domain.MlbAskRepository;
import com.korleaguer.domain.SeasonDates;
import com.korleaguer.domain.SeasonDatesRepository;
import com.korleaguer.support.MlbTeams;
import com.korleaguer.support.MlbTime;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.stereotype.Component;

import java.time.Clock;
import java.time.Instant;
import java.time.LocalDate;
import java.util.ArrayList;
import java.util.List;
import java.util.Objects;
import java.util.Optional;
import java.util.stream.Stream;

/**
 * 선수 페이지 '팀' 칸에 쓸 것을 받아 저장한다(이슈 #573). 대상 팀은 우리 선수의 지금 소속 MLB 구단이다(마이너에 있는 선수의 구단 포함,
 * FA·국내 복귀처럼 소속이 끝난 선수의 마지막 팀은 뺀다).
 * <ul>
 *   <li>순위표(team_standing): 지금 시즌 MLB 30팀을 한 번에(요청 1번).</li>
 *   <li>팀 타자 기록(team_hitter): 대상 팀마다 1번.</li>
 *   <li>둘 다 처음이면 받고, 그 뒤로는 정규시즌 마지막 날(season_dates)까지 하루(UTC 날짜)에 한 번 다시 받는다.
 *       마지막 날이 지난 뒤 한 번 더 받으면(마지막 경기 결과까지 들어간 값) 더 묻지 않는다. 물은 시각은 mlb_ask(STANDINGS·TEAM_HITTERS)에 적는다.</li>
 *   <li>다음 시즌 첫 경기(game): 다음 시즌 개막일을 알고(season_dates) 대상 팀 중 앞으로 경기가 저장돼 있지 않은 팀이 있으면,
 *       그 팀들의 개막부터 OPENING_DAYS일 일정을 받아 경기 표에 저장한다(요청 1번, 하루 한 번, mlb_ask OPENING_GAMES).
 *       개막 시리즈를 해외에서 먼저 치르는 해(도쿄 시리즈 등)에는 나머지 팀의 첫 경기가 일주일쯤 늦어 넉넉히 받는다.</li>
 *   <li>403/429면 그대로 던져 그 실행을 멈춘다. 다른 오류는 그 건만 건너뛰고 다음 수집 때 다시 묻는다.</li>
 * </ul>
 */
@Component
public class TeamSeasonRefresher {

    /** 다음 시즌 개막부터 받는 일정 날 수 */
    static final int OPENING_DAYS = 14;

    private static final Logger log = LoggerFactory.getLogger(TeamSeasonRefresher.class);

    private final MlbClient client;
    private final TeamSeasonWriter writer;
    private final GameWriter gameWriter;
    private final AffiliationRepository affiliations;
    private final GameRepository games;
    private final SeasonDatesRepository seasonDates;
    private final CurrentSeason currentSeason;
    private final MlbAskRepository asks;
    private final Clock clock;

    public TeamSeasonRefresher(MlbClient client, TeamSeasonWriter writer, GameWriter gameWriter,
                               AffiliationRepository affiliations, GameRepository games,
                               SeasonDatesRepository seasonDates, CurrentSeason currentSeason, MlbAskRepository asks,
                               Clock clock) {
        this.client = client;
        this.writer = writer;
        this.gameWriter = gameWriter;
        this.affiliations = affiliations;
        this.games = games;
        this.seasonDates = seasonDates;
        this.currentSeason = currentSeason;
        this.asks = asks;
        this.clock = clock;
    }

    /**
     * 받을 때가 된 순위표·팀 타자 기록과 다음 시즌 첫 경기를 받는다.
     *
     * @return 수집 기록 메시지에 붙일 한 줄. 할 일이 없었으면 빈 문자열
     * @throws MlbBlockedException 403/429
     */
    public String refresh() {
        List<Long> teamIds = teamIds();
        if (teamIds.isEmpty()) {
            return "";
        }
        int season = currentSeason.current();
        Instant now = clock.instant();
        LocalDate seasonEnd = seasonDates.findById(season).map(SeasonDates::getRegularSeasonEnd).orElse(null);
        List<String> done = new ArrayList<>();
        int failed = 0;

        String standingsKey = String.valueOf(season);
        if (due(MlbAsk.Subject.STANDINGS, standingsKey, now, seasonEnd)) {
            try {
                int saved = writer.saveStandings(season, client.getStandings(season));
                asks.markAsked(MlbAsk.Subject.STANDINGS, standingsKey, now);
                done.add("순위표 " + saved + "팀");
            } catch (MlbBlockedException e) {
                throw e;
            } catch (MlbApiException e) {
                log.warn("[mlb] standings {} failed, will retry next ingest ({})", season, e.getMessage());
                failed++;
            }
        }

        int hitterTeams = 0;
        for (long teamId : teamIds) {
            String key = season + " " + teamId;
            if (!due(MlbAsk.Subject.TEAM_HITTERS, key, now, seasonEnd)) {
                continue;
            }
            try {
                writer.saveHitters(season, teamId, client.getTeamHitting(teamId, season));
                asks.markAsked(MlbAsk.Subject.TEAM_HITTERS, key, now);
                hitterTeams++;
            } catch (MlbBlockedException e) {
                throw e;
            } catch (MlbApiException e) {
                log.warn("[mlb] team {} hitters {} failed, will retry next ingest ({})", teamId, season,
                        e.getMessage());
                failed++;
            }
        }
        if (hitterTeams > 0) {
            done.add("팀 타자 " + hitterTeams + "팀");
        }

        try {
            String opening = openingGames(teamIds, now);
            if (!opening.isEmpty()) {
                done.add(opening);
            }
        } catch (MlbBlockedException e) {
            throw e;
        } catch (MlbApiException e) {
            log.warn("[mlb] next season opening games failed, will retry next ingest ({})", e.getMessage());
            failed++;
        }

        if (failed > 0) {
            done.add("팀 정보 실패 " + failed + "건");
        }
        return String.join(", ", done);
    }

    /** 대상 팀: 소속이 끝나지 않은 우리 선수의 MLB 구단(번호 순) */
    List<Long> teamIds() {
        return affiliations.findAllCurrent().stream()
                .map(Affiliation::getTeam)
                .filter(Objects::nonNull)
                .map(team -> team.getMlbTeamId())
                .filter(MlbTeams::isClub)
                .distinct()
                .sorted()
                .toList();
    }

    /**
     * 받을 때가 됐나: 물은 적이 없으면 받는다. 오늘(UTC) 이미 물었으면 받지 않는다. 그 밖에는 마지막으로 물은 날(미국 날짜)이
     * 정규시즌 마지막 날이나 그 전이면 받는다(시즌 중이거나, 끝난 뒤 아직 한 번 더 받지 않았다). 마지막 날을 모르면 받는다.
     */
    private boolean due(MlbAsk.Subject subject, String key, Instant now, LocalDate seasonEnd) {
        Optional<Instant> last = asks.lastAsked(subject, key);
        if (last.isEmpty()) {
            return true;
        }
        if (!last.get().isBefore(UtcDay.startOf(now))) {
            return false;
        }
        return seasonEnd == null || !LocalDate.ofInstant(last.get(), MlbTime.US_EASTERN).isAfter(seasonEnd);
    }

    private String openingGames(List<Long> teamIds, Instant now) {
        LocalDate usToday = LocalDate.ofInstant(now, MlbTime.US_EASTERN);
        Optional<LocalDate> opening = Stream.of(usToday.getYear(), usToday.getYear() + 1)
                .map(seasonDates::findById)
                .flatMap(Optional::stream)
                .map(SeasonDates::getRegularSeasonStart)
                .filter(start -> start != null && start.isAfter(usToday))
                .findFirst();
        if (opening.isEmpty()) {
            return "";
        }
        LocalDate start = opening.get();
        String key = String.valueOf(start.getYear());
        if (asks.askedSince(MlbAsk.Subject.OPENING_GAMES, key, UtcDay.startOf(now))) {
            return "";
        }
        Instant horizon = start.plusDays(OPENING_DAYS + 1L).atStartOfDay(MlbTime.US_EASTERN).toInstant();
        List<Long> missing = teamIds.stream()
                .filter(teamId -> !games.existsTeamGameBetween(List.of(teamId), now, horizon))
                .toList();
        if (missing.isEmpty()) {
            return "";
        }
        List<Long> saved = gameWriter.saveGames(client.getSchedule(missing, start, start.plusDays(OPENING_DAYS)), now);
        asks.markAsked(MlbAsk.Subject.OPENING_GAMES, key, now);
        return start.getYear() + " 개막 일정 " + saved.size() + "경기";
    }
}
