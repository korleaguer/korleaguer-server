-- 기사마다 '이야기 이름'(이슈 #618). 며칠 동안 여러 기사가 따라가는 한 사건의 이름이다(예: '키움 복귀설'). 뉴스 탭 맨 위 알약이 센다.
-- story: 이야기 이름(최대 14자, client.ClaudeStoryNamer). 어느 이야기에도 묶이지 않는 기사와 아직 붙이지 않은 기사는 null
-- story_model: 이름을 붙인(또는 '없음'으로 본) 모델과 지시문 판(예: claude-haiku-5-5/s1). null이면 아직 보지 않았다
-- story_attempts: 답에서 이 기사 줄을 읽지 못한 횟수(몇 번까지만 다시 해 본다). 읽으면 0
-- 블루-그린 배포 중 옛 API와 겹쳐도 안전하다: 옛 API는 이 칸들을 모르고, 새 줄에는 null과 기본값이 들어간다.
alter table news_article add column story varchar(30) null;
alter table news_article add column story_model varchar(50) null;
alter table news_article add column story_attempts int not null default 0;
