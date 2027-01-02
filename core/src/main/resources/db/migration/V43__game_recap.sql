-- 경기 전체 하이라이트(MLB가 경기마다 올리는 2~4분 영상, 이슈 #629). 웹이 우리 선수 장면 다음에 이어 튼다.
-- 경기마다 한 줄이다(같은 경기에 우리 선수가 둘이어도 하나). 주소는 MLB 서버 것을 그대로 둔다.
-- mp4_url과 hls_url이 모두 null이면 물었는데 하이라이트가 없던 경기다. 줄이 있으면 다시 묻지 않는다.
-- 새 표라 블루-그린 배포 중 옛 API와 겹쳐도 안전하다(옛 API는 이 표를 모른다).
create table game_recap (
    game_pk      bigint       not null primary key,
    duration_sec int          null,
    mp4_url      varchar(500) null,
    hls_url      varchar(500) null,
    image_url    varchar(500) null,
    fetched_at   datetime(6)  not null
);
