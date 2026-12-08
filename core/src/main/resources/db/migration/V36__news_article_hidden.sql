-- 관리자가 숨긴 기사(이슈 #530). V35(관리자 역할·작업 기록) 다음이다.
-- hidden_at: 관리자가 숨긴 시각(UTC). 있으면 화면 어디에도 보이지 않고(홈·선수 페이지·뉴스 탭·기사 페이지·거론 구단),
-- 수집도 그 기사에 AI(요약·거론 구단 고르기)를 부르지 않는다. 되살리면 다시 null.
-- 블루-그린 배포 중 옛 API와 겹쳐도 안전하다: 옛 API는 이 칸을 모르고 null을 허용한다(그동안은 숨긴 기사가 옛 API로 보일 수 있다).
alter table news_article add column hidden_at datetime(6) null;
