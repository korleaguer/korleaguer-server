-- 로그인한 사람의 내 선수(이슈 #520). 계정마다 순서 있는 선수 목록이고, 웹 쿠키의 내 선수(최대 20명)와 같은 뜻이다.
-- position은 0부터 화면 순서. 목록을 바꾸면 Hibernate가 자리(position)마다 선수를 바꿔 쓰므로 기본키는 (계정, 자리)다.
-- 한 계정에 같은 선수가 두 번 들어가지 않게 하는 것은 domain.Account가 맡는다(자리를 바꾸는 중간에 잠깐 겹칠 수 있어 DB 제약으로 두지 않는다).
-- 계정을 지우면 함께 지워진다(탈퇴). 새 표만 만들어 블루-그린 배포 중 옛 API와 겹쳐도 안전하다.
create table account_player (
    account_id bigint not null,
    position   int    not null,
    player_id  bigint not null,
    constraint pk_account_player primary key (account_id, position),
    constraint fk_account_player_account foreign key (account_id) references account (id) on delete cascade,
    constraint fk_account_player_player foreign key (player_id) references player (id)
);
