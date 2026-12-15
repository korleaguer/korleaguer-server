package com.korleaguer.api.screen;

import com.korleaguer.api.game.GameLine;
import com.korleaguer.api.game.GameLineAssembler;
import com.korleaguer.api.game.LastGameDay;
import com.korleaguer.api.player.RosterMember;
import com.korleaguer.api.records.GameBuzzFinder;

import com.korleaguer.domain.Player;
import com.korleaguer.support.KoreanTime;
import org.springframework.stereotype.Component;

import java.time.Duration;
import java.time.Instant;
import java.time.LocalDate;
import java.time.OffsetDateTime;
import java.util.Comparator;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Optional;

/**
 * 홈의 "최근 경기"를 고른다. 선수당 한 줄, 구간 안 가장 최근 경기다.
 * 최근 24시간에 경기가 없으면 마지막 경기일(LastGameDay, 한국 날짜)로 대신한다.
 * 시각 미정 경기(GameLine.startTimeTbd)는 시작 시각이 어림이라 '최근'에 넣지 않는다. 어림한 시각이 지나도 아직 하지 않았을 수 있고,
 * 열리지 않은 포스트시즌 경기(if-necessary)는 경기 전으로 남는다. 그런 줄이 끝난 경기를 밀어내거나 대체 화면을 끄지 않게 한다(이슈 #586).
 */
@Component
class RecentGamesFinder {

    private static final Duration RECENT_WINDOW = Duration.ofHours(24);

    private final GameLineAssembler assembler;
    private final LastGameDay lastGameDay;
    private final GameBuzzFinder buzz;

    RecentGamesFinder(GameLineAssembler assembler, LastGameDay lastGameDay, GameBuzzFinder buzz) {
        this.assembler = assembler;
        this.lastGameDay = lastGameDay;
        this.buzz = buzz;
    }

    RecentGames find(List<RosterMember> roster, Instant now) {
        List<GameLine> last24h = latestPerPlayer(assembler.lines(roster, now.minus(RECENT_WINDOW), now));
        if (!last24h.isEmpty()) {
            LocalDate latest = last24h.stream()
                    .map(GameLine::startTimeKst)
                    .max(Comparator.naturalOrder())
                    .map(OffsetDateTime::toLocalDate)
                    .orElseThrow();
            return new RecentGames(false, latest, last24h, buzz.find(players(roster), last24h));
        }

        Optional<LocalDate> lastDay = lastGameDay.find(roster, now);
        if (lastDay.isEmpty()) {
            return new RecentGames(true, null, List.of(), List.of());
        }
        LocalDate day = lastDay.get();
        List<GameLine> lines = assembler.lines(roster, KoreanTime.startOfKstDay(day),
                KoreanTime.startOfKstDay(day.plusDays(1)));
        List<GameLine> latest = latestPerPlayer(lines);
        return new RecentGames(true, day, latest, buzz.find(players(roster), latest));
    }

    private static List<Player> players(List<RosterMember> roster) {
        return roster.stream().map(RosterMember::player).toList();
    }

    // lines는 선수 순, 같은 선수는 최신 경기부터 정렬돼 있다. 시각 미정 경기를 빼고 선수마다 첫 줄만 남긴다.
    private static List<GameLine> latestPerPlayer(List<GameLine> lines) {
        Map<Long, GameLine> latest = new LinkedHashMap<>();
        for (GameLine line : lines) {
            if (!line.startTimeTbd()) {
                latest.putIfAbsent(line.playerId(), line);
            }
        }
        return List.copyOf(latest.values());
    }
}
