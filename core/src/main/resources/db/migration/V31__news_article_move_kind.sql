-- 기사마다 그 선수의 이적 소식 종류(이슈 #504). 비시즌 홈 '이번 겨울 이적 소식' 카드가 읽는다.
-- TRADE_RUMOR(트레이드설) · FA_RUMOR(FA 이적설) · SIGNED(계약) · TEAM_ADDITION(팀이 같은 자리 선수 영입). 이적 소식이 아니거나
-- 아직 고르지 않았으면 null(ingest.NewsTagger가 MLB 선수 지시문 m2부터 함께 고른다).
-- 새 칸(null 허용)이라 블루-그린 배포 중 옛 API와 겹쳐도 안전하다.
alter table news_article add column move_kind varchar(20) null;
