package com.korleaguer.config;

import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.CsvSource;

import static org.assertj.core.api.Assertions.assertThat;

/** 쓴 SQL이 어느 응답을 바꿀 수 있는지 가른다: 모두(ALL), 홈만(HOME, 기사 제목), 영상 목록만(VIDEOS), 없음(NONE) */
class DataChangesTest {

    @ParameterizedTest(name = "{0} → {1}")
    @DisplayName("SQL마다 모든 응답을 바꾸는지, 홈만 바꾸는지, 영상 목록만 바꾸는지, 아무것도 안 바꾸는지 가른다")
    @CsvSource(delimiter = ';', textBlock = """
            insert into game (game_pk,status_state) values (?,?); ALL
            update appearance set hits=? where id=?; ALL
            delete from minor_game_log mgl1_0 where mgl1_0.player_id=?; ALL
            UPDATE `player` SET level=? WHERE id=?; ALL
              insert into team (id) values (?); ALL
            insert into league_average (era,fetched_at,level,runs_per_pa,season,woba) values (?,?,?,?,?,?); ALL
            update league_average set era=?,fetched_at=?,runs_per_pa=?,woba=? where id=?; ALL
            insert into news_article (title) values (?); HOME
            merge into news_article values (?); HOME
            select g1_0.game_pk from game g1_0; NONE
            insert into ingest_log (kind) values (?); NONE
            update ingest_log set status=? where id=?; NONE
            delete from ingest_log where id=?; NONE
            insert into player_game_detail (complete,fetched_at,game_pk,payload,player_id) values (?,?,?,?,?); VIDEOS
            update player_game_detail set payload=? where id=?; VIDEOS
            insert into play_clip (fetched_at,mp4_url,play_id) values (?,?,?); NONE
            insert into player_game_track (fetched_at,game_pk,payload,player_id) values (?,?,?,?); NONE
            update player_game_track set fetched_at=?,payload=? where id=?; NONE
            insert into highlight_title (created_at,prompt_version,title_en,title_ko) values (?,?,?,?); VIDEOS
            update highlight_title set created_at=?,prompt_version=?,title_ko=? where id=?; VIDEOS
            insert into game_recap (duration_sec,fetched_at,game_pk) values (?,?,?); VIDEOS
            insert into photo (key) values (?); NONE
            insert into mlb_ask (ask_key,asked_at,subject) values (?,?,?); NONE
            update mlb_ask set ask_key=?,asked_at=?,subject=? where id=?; NONE
            update flyway_schema_history set success=?; NONE
            insert into account (created_at,last_login_at,provider,provider_subject) values (?,?,?,?); NONE
            update account set last_login_at=? where id=?; NONE
            insert into account_player (account_id,position,player_id) values (?,?,?); NONE
            delete from account_player where account_id=?; NONE
            insert into app_login_code (account_id,expires_at,code_hash) values (?,?,?); NONE
            delete from app_login_code where code_hash=?; NONE
            """)
    void sortsWritesByTheResponsesTheyChange(String sql, DataChanges.Scope expected) {
        // when // then
        assertThat(DataChanges.scopeOf(sql)).isEqualTo(expected);
    }

    @ParameterizedTest(name = "{0} → 전체 {1}, 홈 {2}, 영상 {3}")
    @DisplayName("SQL을 살피면 글자는 그대로 돌려주고, 바뀌는 쪽의 변경 번호만 올린다")
    @CsvSource(delimiter = ';', textBlock = """
            update game set status_state=? where game_pk=?; 1; 0; 0
            insert into news_article (title) values (?); 0; 1; 0
            update player_game_detail set payload=? where id=?; 0; 0; 1
            select * from game; 0; 0; 0
            """)
    void inspectReturnsTheSqlAndBumpsTheMatchingVersion(String sql, long all, long home, long videos) {
        // given
        long allBefore = DataChanges.version();
        long homeBefore = DataChanges.homeVersion();
        long videosBefore = DataChanges.videosVersion();

        // when // then
        assertThat(new DataChanges().inspect(sql)).isEqualTo(sql);
        assertThat(DataChanges.version() - allBefore).isEqualTo(all);
        assertThat(DataChanges.homeVersion() - homeBefore).isEqualTo(home);
        assertThat(DataChanges.videosVersion() - videosBefore).isEqualTo(videos);
    }
}
