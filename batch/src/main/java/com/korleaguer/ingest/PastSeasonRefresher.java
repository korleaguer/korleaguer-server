package com.korleaguer.ingest;

import com.korleaguer.config.CurrentSeason;
import com.korleaguer.config.DataMode;
import com.korleaguer.domain.KoreanMlbSeason;
import com.korleaguer.domain.KoreanMlbSeasonRepository;
import com.korleaguer.domain.Player;
import com.korleaguer.domain.PlayerRepository;
import com.korleaguer.domain.PlayerSeasonRepository;
import org.springframework.stereotype.Component;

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
 *   <li>샘플 모드에는 샘플 시즌 경기만 있어 받지 않는다.</li>
 * </ul>
 */
@Component
public class PastSeasonRefresher {

    /** 영상을 찾는 첫 시즌. MLB 영상 목록에 선수 번호가 붙어 우리 선수 영상을 고를 수 있는 것이 2019 시즌부터다 */
    static final int FIRST_SEASON = 2019;

    private final PlayerRepository players;
    private final KoreanMlbSeasonRepository playedSeasons;
    private final PlayerSeasonRepository savedSeasons;
    private final GameIngest gameIngest;
    private final CurrentSeason currentSeason;
    private final DataMode dataMode;

    public PastSeasonRefresher(PlayerRepository players, KoreanMlbSeasonRepository playedSeasons,
                               PlayerSeasonRepository savedSeasons, GameIngest gameIngest,
                               CurrentSeason currentSeason, DataMode dataMode) {
        this.players = players;
        this.playedSeasons = playedSeasons;
        this.savedSeasons = savedSeasons;
        this.gameIngest = gameIngest;
        this.currentSeason = currentSeason;
        this.dataMode = dataMode;
    }

    /**
     * 아직 안 받은 지난 시즌 가운데 가장 최근 것 하나를 받는다.
     *
     * @return 수집 기록 메시지에 붙일 한 줄. 할 일이 없었으면 빈 문자열
     */
    public String refresh() {
        if (dataMode == DataMode.SAMPLE) {
            return "";
        }
        Map<Long, Player> byMlbId = players.findByMlbIdIsNotNull().stream()
                .collect(Collectors.toMap(Player::getMlbId, Function.identity()));
        Map<Integer, Set<Player>> missing = playedSeasons
                .findByMlbIdInAndSeasonBetween(byMlbId.keySet(), FIRST_SEASON, currentSeason.current() - 1).stream()
                .filter(s -> s.counts().games() != null && s.counts().games() > 0)
                .filter(s -> !savedSeasons.exists(byMlbId.get(s.getMlbId()).getId(), s.getSeason()))
                .collect(Collectors.groupingBy(KoreanMlbSeason::getSeason,
                        () -> new TreeMap<>(Comparator.reverseOrder()),
                        Collectors.mapping(s -> byMlbId.get(s.getMlbId()), Collectors.toSet())));
        return missing.entrySet().stream()
                .findFirst()
                .map(newest -> gameIngest.backfillSeason(List.copyOf(newest.getValue()), newest.getKey()))
                .orElse("");
    }
}
