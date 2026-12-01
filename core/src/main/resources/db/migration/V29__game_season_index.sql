-- 시즌으로 경기를 거르는 조회가 경기 표 전체를 훑지 않게 (season, season_type) 인덱스를 단다(이슈 #388).
-- 쓰는 곳: AppearanceRepository.findSeason·findSeasonInGamesOf, GameRepository.findTeamSeasonGames·countFinalGames.
-- 지금은 한 시즌(892줄)뿐이라 차이가 작지만, 시즌이 쌓이면 그 시즌 줄만 읽는다
-- (운영 백업에 시즌 다섯 개를 더 넣은 로컬 MySQL 8.4 시험: 5,352줄 훑기 → 870줄 인덱스 조회).
-- 인덱스만 더하므로 블루-그린 배포 중 옛 API와 겹쳐도 안전하다(MySQL 8.4는 잠그지 않고 만든다).
create index idx_game_season_type on game (season, season_type);
