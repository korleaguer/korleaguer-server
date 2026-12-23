package com.korleaguer.ingest;

import com.korleaguer.client.MlbPlayByPlay;
import com.korleaguer.domain.PlayTrack;

import java.util.List;
import java.util.Objects;

/**
 * MLB 타석별 기록의 타석 하나에서 공 기록(PlayTrack)을 만든다(네트워크 없음, 이슈 #598).
 * 공마다 궤적 좌표·구종·구속·판정을 담고, 타석에는 시작할 때와 끝난 뒤의 주자·아웃·점수, 타구가 간 곳을 담는다.
 */
final class PlayTracks {

    /** MLB 구장 그림(250×250)에서 홈플레이트 자리와 한 칸의 길이(피트). Baseball Savant가 타구 위치를 피트로 바꿀 때 쓰는 값 */
    private static final double HOME_X = 125.42;
    private static final double HOME_Y = 198.27;
    private static final double FEET_PER_UNIT = 2.5;
    /** 연장 이닝을 2루 주자와 함께 시작한다는 동작(MLB 정규시즌 10회부터) */
    private static final String RUNNER_PLACED = "runner_placed";

    private PlayTracks() {
    }

    /**
     * @param play   공 기록을 만들 타석
     * @param before 경기에서 바로 앞 줄(타석, 또는 타석을 끝낸 주루 플레이). 경기 첫 타석이면 null.
     *               같은 이닝 같은 공격이면 그 줄이 끝났을 때의 주자·아웃이 이 타석을 시작할 때의 상황이다.
     *               이닝 첫 타석은 주자 없이 시작하고, 연장 이닝이면 MLB가 이 타석에 적어 주는 2루 주자만 있다
     * @return 공이 하나도 없는 타석(공 없이 준 고의4구)이면 null
     */
    static PlayTrack of(MlbPlayByPlay.Play play, MlbPlayByPlay.Play before) {
        List<MlbPlayByPlay.Event> pitches = GameDetails.pitches(play);
        if (pitches.isEmpty()) {
            return null;
        }
        MlbPlayByPlay.Matchup matchup = play.matchup();
        MlbPlayByPlay.Matchup start = sameHalfInning(play, before) ? before.matchup() : null;
        int awayBefore = before == null || before.result() == null ? 0 : orZero(before.result().awayScore());
        int homeBefore = before == null || before.result() == null ? 0 : orZero(before.result().homeScore());
        int outsAfter = play.count() == null ? 0 : orZero(play.count().outs());
        return new PlayTrack(
                side(matchup.batSide()),
                side(matchup.pitchHand()),
                start != null && start.postOnFirst() != null,
                start != null ? start.postOnSecond() != null : runnerPlaced(play),
                start != null && start.postOnThird() != null,
                start == null || before.count() == null ? 0 : orZero(before.count().outs()),
                outsAfter,
                awayBefore,
                homeBefore,
                play.result().awayScore() == null ? awayBefore : play.result().awayScore(),
                play.result().homeScore() == null ? homeBefore : play.result().homeScore(),
                runnersAfter(matchup, outsAfter),
                hitSpot(pitches.getLast().hitData()),
                pitches.stream().map(PlayTracks::pitch).toList());
    }

    // 이닝이 끝나면(3아웃) 남은 주자는 없는 것으로 본다. MLB도 그 타석에는 주자를 적지 않는다
    private static PlayTrack.Runners runnersAfter(MlbPlayByPlay.Matchup matchup, int outsAfter) {
        if (outsAfter >= 3) {
            return new PlayTrack.Runners(false, false, false);
        }
        return new PlayTrack.Runners(
                matchup.postOnFirst() != null, matchup.postOnSecond() != null, matchup.postOnThird() != null);
    }

    // 연장 이닝 첫 타석: MLB가 타석의 동작 목록에 '○○ starts inning at 2nd base'를 적어 준다
    private static boolean runnerPlaced(MlbPlayByPlay.Play play) {
        return play.playEvents() != null && play.playEvents().stream()
                .anyMatch(e -> e != null && e.details() != null && RUNNER_PLACED.equals(e.details().eventType()));
    }

    private static boolean sameHalfInning(MlbPlayByPlay.Play play, MlbPlayByPlay.Play before) {
        if (before == null || before.matchup() == null || before.about() == null || play.about() == null) {
            return false;
        }
        return Objects.equals(play.about().inning(), before.about().inning())
                && Objects.equals(play.about().halfInning(), before.about().halfInning());
    }

    private static PlayTrack.Pitch pitch(MlbPlayByPlay.Event event) {
        MlbPlayByPlay.Details details = event.details();
        MlbPlayByPlay.PitchData data = event.pitchData();
        MlbPlayByPlay.Count count = event.count();
        String call = call(details);
        return new PlayTrack.Pitch(
                call,
                callKo(details, call),
                details == null ? null : GameDetails.pitchKo(details.type()),
                data == null ? null : GameDetails.kmh(data.startSpeed()),
                count == null ? 0 : orZero(count.balls()),
                count == null ? 0 : orZero(count.strikes()),
                flight(data));
    }

    /**
     * MLB 공 결과 코드(/api/v1/pitchCodes, 2026-12-23 확인)를 판정 종류로 묶는다.
     * 모르는 코드는 MLB가 함께 주는 표시(인플레이·스트라이크)로 가른다
     */
    private static String call(MlbPlayByPlay.Details details) {
        String code = details == null || details.code() == null ? "" : details.code();
        return switch (code) {
            case "B", "*B", "I", "P" -> PlayTrack.BALL;
            case "H" -> PlayTrack.HIT_BY_PITCH;
            case "C", "K" -> PlayTrack.CALLED_STRIKE;
            case "S", "W", "Q", "M" -> PlayTrack.SWINGING_STRIKE;
            case "F", "R", "L", "T", "O" -> PlayTrack.FOUL;
            case "X", "D", "E", "Y", "J", "Z" -> PlayTrack.IN_PLAY;
            default -> {
                if (details != null && Boolean.TRUE.equals(details.isInPlay())) {
                    yield PlayTrack.IN_PLAY;
                }
                yield details != null && Boolean.TRUE.equals(details.isStrike())
                        ? PlayTrack.CALLED_STRIKE : PlayTrack.BALL;
            }
        };
    }

    /** 한국 중계 말. 번트·파울팁은 따로 부르고, 모르는 코드는 MLB 영어 설명 그대로 */
    private static String callKo(MlbPlayByPlay.Details details, String call) {
        String code = details == null || details.code() == null ? "" : details.code();
        return switch (code) {
            case "M" -> "번트 헛스윙";
            case "L" -> "번트 파울";
            case "T" -> "파울팁";
            case "O" -> "번트 파울팁";
            case "B", "*B", "I", "P" -> "볼";
            case "H" -> "몸에 맞는 공";
            case "C", "K" -> "스트라이크";
            case "S", "W", "Q" -> "헛스윙";
            case "F", "R" -> "파울";
            case "X", "D", "E", "Y", "J", "Z" -> "타격";
            default -> details != null && details.description() != null ? details.description() : switch (call) {
                case PlayTrack.IN_PLAY -> "타격";
                case PlayTrack.CALLED_STRIKE -> "스트라이크";
                default -> "볼";
            };
        };
    }

    /** 궤적 값이 하나라도 빠지면 그릴 수 없어 null(공을 놓은 거리 extension만 없어도 된다) */
    private static PlayTrack.Flight flight(MlbPlayByPlay.PitchData data) {
        MlbPlayByPlay.PitchCoordinates c = data == null ? null : data.coordinates();
        if (c == null || anyNull(c.x0(), c.y0(), c.z0(), c.vX0(), c.vY0(), c.vZ0(), c.aX(), c.aY(), c.aZ(),
                data.plateTime(), data.strikeZoneTop(), data.strikeZoneBottom())) {
            return null;
        }
        return new PlayTrack.Flight(
                round3(c.x0()), round3(c.y0()), round3(c.z0()),
                round3(c.vX0()), round3(c.vY0()), round3(c.vZ0()),
                round3(c.aX()), round3(c.aY()), round3(c.aZ()),
                round3(data.plateTime()),
                data.extension() == null ? null : round3(data.extension()),
                round3(data.strikeZoneTop()),
                round3(data.strikeZoneBottom()));
    }

    /** MLB 구장 그림의 점을 홈플레이트에서 잰 피트로 바꾼다(오른쪽이 +x, 중견수 쪽이 +y) */
    private static PlayTrack.HitSpot hitSpot(MlbPlayByPlay.HitData hit) {
        MlbPlayByPlay.HitCoordinates c = hit == null ? null : hit.coordinates();
        if (c == null || c.coordX() == null || c.coordY() == null) {
            return null;
        }
        return new PlayTrack.HitSpot(
                Math.round((c.coordX() - HOME_X) * FEET_PER_UNIT * 10) / 10.0,
                Math.round((HOME_Y - c.coordY()) * FEET_PER_UNIT * 10) / 10.0);
    }

    private static String side(MlbPlayByPlay.Side side) {
        String code = side == null ? null : side.code();
        return "L".equals(code) || "R".equals(code) ? code : null;
    }

    private static boolean anyNull(Double... values) {
        for (Double value : values) {
            if (value == null) {
                return true;
            }
        }
        return false;
    }

    private static double round3(double value) {
        return Math.round(value * 1000) / 1000.0;
    }

    private static int orZero(Integer value) {
        return value == null ? 0 : value;
    }
}
