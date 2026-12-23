package com.korleaguer.ingest;

import com.korleaguer.client.MlbApiException;
import com.korleaguer.client.MlbBlockedException;
import com.korleaguer.config.CurrentSeason;
import com.korleaguer.config.DataMode;
import com.korleaguer.domain.KoreanMlbSeason;
import com.korleaguer.domain.KoreanMlbSeasonRepository;
import com.korleaguer.domain.MlbAsk;
import com.korleaguer.domain.MlbAskRepository;
import com.korleaguer.domain.Player;
import com.korleaguer.domain.PlayerRepository;
import com.korleaguer.domain.PlayerSeasonRepository;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.stereotype.Component;

import java.time.Clock;
import java.time.Instant;
import java.util.Comparator;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.TreeMap;
import java.util.function.Function;
import java.util.stream.Collectors;

/**
 * 명단 선수가 메이저에서 뛴 지난 시즌의 경기와 기록을 받는다(이슈 #594). 영상 목록(GET /api/videos)이 지난 시즌 하이라이트를
 * 찾을 때만 쓴다. 하이라이트는 여기서 넣은 경기를 경기 상세 채우기(GameDetailIngest.fill)가 최근 경기부터 조금씩 받는다.
 * <ul>
 *   <li>받는 시즌: FIRST_SEASON부터 지난 시즌까지, 한국인 역대 기록(korean_mlb_season)에 출전이 있는 시즌만. 안 뛴 시즌은 묻지 않는다.</li>
 *   <li>따라잡기 한 번에 한 시즌씩, 최근 시즌부터. 그 시즌에 뛴 선수를 한꺼번에 받아 일정 요청을 한 번으로 줄인다
 *       (선수마다 2번 + 일정 1번 + 그 팀들의 포스트시즌 경기마다 1~3번).</li>
 *   <li>한 번 받은 시즌은 선수·시즌 "받았음" 표시(player_season)로 다시 받지 않는다. 명단에 새 선수가 들어오면 그 선수 것만 받는다.</li>
 *   <li>실패했거나 빈 답이 온 선수·시즌은 그날(UTC 날짜) 다시 묻지 않고 다음 시즌으로 넘어간다. 한 시즌이 계속 실패해도 더 오래된 시즌과
 *       뒤의 수집 단계가 막히지 않는다.</li>
 *   <li>받을 시즌이 없으면 지난 포스트시즌 경기 가운데 박스스코어를 받지 못한 것을 다시 받는다.</li>
 *   <li>샘플 모드에는 샘플 시즌 경기만 있어 받지 않는다.</li>
 * </ul>
 */
@Component
public class PastSeasonRefresher {

    private static final Logger log = LoggerFactory.getLogger(PastSeasonRefresher.class);

    /** 영상을 찾는 첫 시즌. MLB 영상 목록에 선수 번호가 붙어 우리 선수 영상을 고를 수 있는 것이 2019 시즌부터다 */
    static final int FIRST_SEASON = 2019;

    private final PlayerRepository players;
    private final KoreanMlbSeasonRepository playedSeasons;
    private final PlayerSeasonRepository savedSeasons;
    private final GameIngest gameIngest;
    private final CurrentSeason currentSeason;
    private final DataMode dataMode;
    private final MlbAskRepository asks;
    private final Clock clock;

    public PastSeasonRefresher(PlayerRepository players, KoreanMlbSeasonRepository playedSeasons,
                               PlayerSeasonRepository savedSeasons, GameIngest gameIngest,
                               CurrentSeason currentSeason, DataMode dataMode, MlbAskRepository asks, Clock clock) {
        this.players = players;
        this.playedSeasons = playedSeasons;
        this.savedSeasons = savedSeasons;
        this.gameIngest = gameIngest;
        this.currentSeason = currentSeason;
        this.dataMode = dataMode;
        this.asks = asks;
        this.clock = clock;
    }

    /**
     * 아직 안 받은 지난 시즌 가운데 가장 최근 것 하나를 받는다.
     *
     * @return 수집 기록 메시지에 붙일 한 줄. 할 일이 없었으면 빈 문자열
     * @throws MlbBlockedException 403/429
     */
    public String refresh() {
        if (dataMode == DataMode.SAMPLE) {
            return "";
        }
        Instant now = clock.instant();
        Set<String> failedToday = Set.copyOf(
                asks.findKeysAskedSince(MlbAsk.Subject.PAST_SEASON_FAILED, UtcDay.startOf(now)));
        Map<Long, Player> byMlbId = players.findByMlbIdIsNotNull().stream()
                .collect(Collectors.toMap(Player::getMlbId, Function.identity()));
        Map<Integer, Set<Player>> missing = playedSeasons
                .findByMlbIdInAndSeasonBetween(byMlbId.keySet(), FIRST_SEASON, currentSeason.current() - 1).stream()
                .filter(s -> s.counts().games() != null && s.counts().games() > 0)
                .filter(s -> !savedSeasons.exists(byMlbId.get(s.getMlbId()).getId(), s.getSeason()))
                .filter(s -> !failedToday.contains(askKey(s.getSeason(), s.getMlbId())))
                .collect(Collectors.groupingBy(KoreanMlbSeason::getSeason,
                        () -> new TreeMap<>(Comparator.reverseOrder()),
                        Collectors.mapping(s -> byMlbId.get(s.getMlbId()), Collectors.toSet())));
        return missing.entrySet().stream()
                .findFirst()
                .map(newest -> receive(newest.getKey(), List.copyOf(newest.getValue()), now))
                .orElseGet(gameIngest::retryPastPostseason);
    }

    private String receive(int season, List<Player> targets, Instant now) {
        String message;
        try {
            message = gameIngest.backfillSeason(targets, season);
        } catch (MlbBlockedException e) {
            throw e;
        } catch (MlbApiException e) {
            log.warn("[mlb] past season {} failed, will retry tomorrow ({})", season, e.getMessage());
            message = "시즌 " + season + " 받기 실패";
        }
        targets.stream()
                .filter(p -> !savedSeasons.exists(p.getId(), season))
                .forEach(p -> asks.markAsked(MlbAsk.Subject.PAST_SEASON_FAILED, askKey(season, p.getMlbId()), now));
        return message;
    }

    /** mlb_ask에 적는 열쇠: '시즌 MLB 선수 번호' */
    private static String askKey(int season, long mlbId) {
        return season + " " + mlbId;
    }
}
