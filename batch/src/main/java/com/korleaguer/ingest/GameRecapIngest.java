package com.korleaguer.ingest;

import com.korleaguer.client.MlbApiException;
import com.korleaguer.client.MlbBlockedException;
import com.korleaguer.client.MlbClient;
import com.korleaguer.client.MlbGameContent;
import com.korleaguer.domain.GameDetail.GameHighlight;
import com.korleaguer.domain.GameRecap;
import com.korleaguer.domain.GameRecapRepository;
import com.korleaguer.domain.MlbAsk;
import com.korleaguer.domain.MlbAskRepository;
import org.jspecify.annotations.Nullable;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.dao.DataIntegrityViolationException;
import org.springframework.stereotype.Component;

import java.time.Clock;
import java.time.Instant;
import java.util.Set;

/**
 * 경기 전체 하이라이트(MLB가 경기마다 올리는 2~4분 영상, 이슈 #629)를 game_recap에 경기마다 한 줄로 둔다.
 * <ul>
 *   <li>새 경기: 경기 상세를 받을 때 함께 온 영상 목록에서 만든다(keep. MLB 요청이 늘지 않는다).</li>
 *   <li>이 기능 전에 받아 굳은 지난 경기: 우리 선수 영상이 있는 경기만 영상 목록을 다시 받아 조금씩 채운다(fill).
 *       다 채우면 MLB를 부르지 않는다.</li>
 *   <li>하이라이트가 없는 경기는 주소가 빈 줄을 남겨 다시 묻지 않는다. 받다 실패한 경기는 GameDetailIngest.RETRY_AFTER 뒤에 다시 묻는다.</li>
 * </ul>
 */
@Component
public class GameRecapIngest {

    private static final Logger log = LoggerFactory.getLogger(GameRecapIngest.class);

    private final MlbClient client;
    private final GameRecapRepository recaps;
    private final MlbAskRepository asks;
    private final Clock clock;

    public GameRecapIngest(MlbClient client, GameRecapRepository recaps, MlbAskRepository asks, Clock clock) {
        this.client = client;
        this.recaps = recaps;
        this.asks = asks;
        this.clock = clock;
    }

    /**
     * 경기 상세와 함께 받은 영상 목록에서 하이라이트를 저장한다. 아직 올라오지 않았으면, 상세를 굳힐 때(complete)만 '없음'을 남긴다.
     * 그 전에는 줄을 두지 않아 다음에 받을 때 다시 본다
     * 먼저 받아 둔 하이라이트가 있으면 '없음'으로 덮지 않는다
     */
    public void keep(long gamePk, MlbGameContent content, boolean complete, Instant now) {
        GameHighlight video = GameDetails.recap(content);
        if (video != null || (complete && !recaps.existsById(gamePk))) {
            store(gamePk, video, now);
        }
    }

    /**
     * 우리 선수 영상은 있는데 하이라이트를 아직 안 물은 지난 경기를 경기 번호가 큰 것부터 limit경기까지 채운다(경기당 요청 1번).
     * 실패한 경기도 limit에 센다.
     *
     * @throws MlbBlockedException 403/429
     */
    public String fill(int limit) {
        Instant now = clock.instant();
        Set<String> failed = Set.copyOf(asks.findKeysAskedSince(MlbAsk.Subject.GAME_RECAP_FAILED,
                now.minus(GameDetailIngest.RETRY_AFTER)));
        int asked = 0;
        int saved = 0;
        for (long gamePk : recaps.findGamesWithVideosButNoRecap()) {
            if (failed.contains(String.valueOf(gamePk))) {
                continue;
            }
            if (asked == limit) {
                break;
            }
            asked++;
            try {
                store(gamePk, GameDetails.recap(client.getGameContent(gamePk)), now);
                saved++;
            } catch (MlbBlockedException e) {
                throw e;
            } catch (MlbApiException e) {
                log.warn("[mlb] game recap {} failed, will retry in {} ({})", gamePk, GameDetailIngest.RETRY_AFTER,
                        e.getMessage());
                asks.markAsked(MlbAsk.Subject.GAME_RECAP_FAILED, String.valueOf(gamePk), now);
            } catch (RuntimeException e) {
                if (Thread.currentThread().isInterrupted()) {
                    // 서버가 내려가며 끊긴 것이다. 이 경기의 잘못이 아니라 적지 않고 올린다(GameDetailIngest.fillTracks와 같다)
                    throw e;
                }
                // 예상 못 한 오류. 던지면 따라잡기의 뒤 단계가 돌지 않고 이 경기가 실행마다 맨 앞에 다시 잡힌다. 이 경기만 건너뛴다
                log.error("[mlb] game recap {} could not be built, will retry in {}", gamePk,
                        GameDetailIngest.RETRY_AFTER, e);
                asks.markAsked(MlbAsk.Subject.GAME_RECAP_FAILED, String.valueOf(gamePk), now);
            }
        }
        return saved == 0 ? "" : "경기 하이라이트 " + saved + "경기";
    }

    private void store(long gamePk, @Nullable GameHighlight video, Instant now) {
        GameRecap row = recaps.findById(gamePk).orElseGet(() -> new GameRecap(gamePk));
        row.update(video, now);
        try {
            recaps.save(row);
        } catch (DataIntegrityViolationException e) {
            // 배포 중 겹쳐 뜬 다른 서버가 같은 경기를 방금 넣었다. 그쪽이 받은 것을 그대로 둔다.
            // 바깥 트랜잭션이 없어야 잡고 끝난다(DuplicateKeyOutsideTransactionTest)
            log.debug("game recap {} saved by another server", gamePk);
        }
    }
}
