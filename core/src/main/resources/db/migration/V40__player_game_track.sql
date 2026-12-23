-- 타석마다 들어온 공 기록(이슈 #598). V39(시작 시각 미정) 다음이다.
-- player_game_track: 한 선수의 한 경기에서 타석마다 들어온 공 전부(궤적 좌표·구종·구속·판정)와 그 타석의 주자·아웃·점수를
--   '타석 마지막 공 번호 → 기록' JSON으로 둔다(domain.PlayTrack). 웹 '타석 다시 보기'가 쓴다.
--   경기 상세(player_game_detail)와 같은 MLB 응답(playByPlay)에서 만들어 함께 저장한다.
-- player_game_detail에 칸을 더하지 않고 표를 따로 둔다: 그 표의 payload(varchar 15000)는 이미 한 줄 크기 한계(65,535바이트)에
--   가깝고, 공 기록은 선발 투수 경기면 수십 KB라 상세를 여러 줄 읽는 곳이 함께 읽으면 안 된다.
-- 새 표라 블루-그린 배포 중 옛 API와 겹쳐도 안전하다(옛 API는 이 표를 모른다).
create table player_game_track (
    id         bigint      not null auto_increment primary key,
    player_id  bigint      not null,
    game_pk    bigint      not null,
    payload    mediumtext  not null,
    fetched_at datetime(6) not null,
    constraint uk_player_game_track unique (player_id, game_pk),
    constraint fk_player_game_track_player foreign key (player_id) references player (id)
);
