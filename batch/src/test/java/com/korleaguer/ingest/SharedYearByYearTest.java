package com.korleaguer.ingest;

import com.korleaguer.client.MlbApiException;
import com.korleaguer.client.MlbClient;
import com.korleaguer.client.MlbSeasonSplit;
import com.korleaguer.client.SampleMlbClient;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;

import java.util.List;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

/** 수집 한 번 동안 선수 시즌별 기록을 선수·묶음마다 한 번만 받는다(이슈 #345) */
class SharedYearByYearTest {

    private static final long LEE = 808982L;

    @Test
    @DisplayName("같은 실행에서 같은 선수·묶음은 한 번만 묻고, 묶음이 다르면 따로 묻는다")
    void sameKeyIsAskedOnce() {
        // given
        SampleMlbClient client = new SampleMlbClient(SampleMlbClient.Data.empty());
        SharedYearByYear yearByYear = new SharedYearByYear(client);

        // when
        yearByYear.get(LEE, MlbClient.Group.HITTING);
        yearByYear.get(LEE, MlbClient.Group.HITTING);
        yearByYear.get(LEE, MlbClient.Group.PITCHING);

        // then
        assertThat(client.requestCount()).isEqualTo(2);
    }

    @Test
    @DisplayName("실행이 끝나 비운 뒤에는 다시 묻는다")
    void clearAsksAgain() {
        // given
        SampleMlbClient client = new SampleMlbClient(SampleMlbClient.Data.empty());
        SharedYearByYear yearByYear = new SharedYearByYear(client);
        yearByYear.get(LEE, MlbClient.Group.HITTING);

        // when
        yearByYear.clear();
        yearByYear.get(LEE, MlbClient.Group.HITTING);

        // then
        assertThat(client.requestCount()).isEqualTo(2);
    }

    @Test
    @DisplayName("요청이 실패하면 담지 않고 같은 실행에서 다음에 부를 때 다시 묻는다")
    void failureIsNotKept() {
        // given
        int[] calls = {0};
        SharedYearByYear yearByYear = new SharedYearByYear(new SampleMlbClient(SampleMlbClient.Data.empty()) {
            @Override
            public List<MlbSeasonSplit> getYearByYear(long personId, Group group) {
                calls[0]++;
                if (calls[0] == 1) {
                    throw new MlbApiException("MLB request failed: yearByYear (500)", null);
                }
                return super.getYearByYear(personId, group);
            }
        });

        // when // then
        assertThatThrownBy(() -> yearByYear.get(LEE, MlbClient.Group.HITTING)).isInstanceOf(MlbApiException.class);
        assertThat(yearByYear.get(LEE, MlbClient.Group.HITTING)).isEmpty();
        assertThat(calls[0]).isEqualTo(2);
    }
}
