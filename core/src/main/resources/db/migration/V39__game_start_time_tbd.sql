-- MLB가 시작 시각을 아직 정하지 않은 경기(이슈 #586). V38(팀 순위·팀 타자) 다음이다.
-- start_time_tbd: 경기 전이고 MLB 일정의 status.startTimeTBD가 true였다. 그동안 start_time_utc는 MLB의 임시 시각(대개 미국
-- 동부 새벽) 대신 공식 날짜 다음 날 한국 12:00으로 어림해 둔다(Game.assumedStartTime). 화면은 이 칸을 보고 시각을 숨긴다.
-- MLB가 시각을 정하면 그 경기 일정을 다시 받을 때 실제 시각과 false로 덮인다(시즌 중에는 그 경기 날, Game 설명).
-- 이미 임시 시각으로 저장된 다음 시즌 개막 경기는 개막 일정을 날마다 다시 받을 때 고쳐진다.
-- 블루-그린 배포 중 옛 API와 겹쳐도 안전하다: 옛 API는 이 칸을 모르고, 새로 넣는 줄은 기본값 false가 된다.
alter table game add column start_time_tbd boolean not null default false;
