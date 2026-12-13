-- 선수 페이지 '팀' 칸(이슈 #573). 우리 선수 지금 소속 팀의 시즌 순위와, 그 팀 타자 안에서 우리 선수가 몇 위인지 보이려고 둔다.
-- 수집기(ingest.TeamSeasonRefresher)가 MLB에서 받아 덮어쓰고, 화면용 API는 이 두 표만 읽는다.
--
-- team_standing: MLB 30개 구단의 한 시즌 정규시즌 순위(standings 한 번에 30팀). (season, mlb_team_id)마다 한 줄.
--   games_back: 지구 1위와 경기 차(1위는 0). wild_card_games_back: 와일드카드 마지막 자리와 경기 차(뒤지면 +, 앞서면 -,
--   딱 마지막 자리면 0). 지구 1위는 와일드카드 순위가 없어 wild_card_rank·wild_card_games_back이 null이다.
-- team_hitter: 한 팀의 한 시즌 타자별 기록(그 팀에서 뛴 것만, 타석이 있는 선수만). (season, mlb_team_id, person_id)마다 한 줄.
--   person_id는 MLB 선수 번호다(우리 선수 표에 없는 팀 동료가 대부분이다).
-- 새 표 둘이라 블루-그린 배포 중 옛 API와 겹쳐도 안전하다(옛 API는 이 표를 모른다).
create table team_standing (
    id                   bigint not null auto_increment primary key,
    season               int    not null,
    mlb_team_id          bigint not null,
    league_id            bigint,
    division_id          bigint,
    division_rank        int,
    wins                 int    not null,
    losses               int    not null,
    games_back           double not null,
    wild_card_rank       int,
    wild_card_games_back double,
    constraint uk_team_standing unique (season, mlb_team_id)
);

create table team_hitter (
    id                bigint not null auto_increment primary key,
    season            int    not null,
    mlb_team_id       bigint not null,
    person_id         bigint not null,
    games             int    not null,
    plate_appearances int    not null,
    hits              int    not null,
    home_runs         int    not null,
    stolen_bases      int    not null,
    constraint uk_team_hitter unique (season, mlb_team_id, person_id)
);
