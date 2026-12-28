-- 공정 흐름. Lot 이 어떤 순서로 무엇을 지나는지를 정의한다.
create table if not exists route (
    route_id    varchar(32)  primary key,
    description varchar(200) not null
);

create table if not exists route_step (
    route_id  varchar(32) not null references route (route_id),
    step_no   int         not null,
    step_name varchar(64) not null,
    recipe_id varchar(64) not null,
    primary key (route_id, step_no)
);

-- 진행 중인 작업 단위. 지금 어느 스텝에 있는지는 장비가 아니라 이 표가 답한다.
create table if not exists lot (
    lot_id       varchar(32) primary key,
    route_id     varchar(32) not null references route (route_id),
    current_step int         not null,
    status       varchar(16) not null,
    created_at   timestamptz not null default now(),
    updated_at   timestamptz not null default now()
);

-- 대기 중인 Lot 을 오래 기다린 차례로 집어내는 경로.
create index if not exists lot_waiting_idx on lot (status, updated_at);

-- 스텝별 In/Out 이력. 닫히지 않은 행이 곧 "지금 그 장비에서 돌고 있다"는 뜻이다.
create table if not exists lot_history (
    history_id   bigserial   primary key,
    lot_id       varchar(32) not null references lot (lot_id),
    step_no      int         not null,
    equipment_id varchar(32) not null,
    chamber_id   varchar(32) not null,
    recipe_id    varchar(64) not null,
    tracked_in   timestamptz not null default now(),
    tracked_out  timestamptz,
    result       varchar(16)
);

-- 한 Lot 은 같은 때에 한 곳에서만 돈다. 중복 투입을 응용이 아니라 데이터베이스가 막는다.
create unique index if not exists lot_history_open_uq on lot_history (lot_id) where tracked_out is null;

create index if not exists lot_history_lot_idx on lot_history (lot_id, step_no);

-- 장비가 보내온 이벤트. 해석에 실패하더라도 받은 사실 자체는 잃지 않는다.
create table if not exists event_report (
    report_id    bigserial   primary key,
    equipment_id varchar(32) not null,
    event_id     bigint      not null,
    chamber_id   varchar(32),
    lot_id       varchar(32),
    received_at  timestamptz not null default now(),
    body         text        not null
);

create index if not exists event_report_lot_idx on event_report (lot_id, received_at);

-- 장비가 알려 온 이상. 걸림과 풀림이 각각 한 줄로 남아, 나중에 멈춰 선 구간을 되짚을 수 있다.
create table if not exists alarm_history (
    alarm_seq    bigserial    primary key,
    equipment_id varchar(32)  not null,
    alarm_id     bigint       not null,
    alarm_text   varchar(200) not null,
    raised       boolean      not null,
    occurred_at  timestamptz  not null default now()
);

create index if not exists alarm_history_equipment_idx on alarm_history (equipment_id, occurred_at);
