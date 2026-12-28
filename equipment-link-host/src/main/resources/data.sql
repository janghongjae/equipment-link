-- 기동하면 바로 흘러갈 것이 있도록 흐름 하나와 Lot 을 깔아 둔다.
insert into route (route_id, description) values ('R-LOGIC', '세 칸짜리 흐름')
    on conflict (route_id) do nothing;

insert into route_step (route_id, step_no, step_name, recipe_id) values
    ('R-LOGIC', 1, 'CLEAN', 'RECIPE-A'),
    ('R-LOGIC', 2, 'ETCH', 'RECIPE-B'),
    ('R-LOGIC', 3, 'INSPECT', 'RECIPE-A')
    on conflict (route_id, step_no) do nothing;

insert into lot (lot_id, route_id, current_step, status) values
    ('LOT-0001', 'R-LOGIC', 1, 'WAITING'),
    ('LOT-0002', 'R-LOGIC', 1, 'WAITING'),
    ('LOT-0003', 'R-LOGIC', 1, 'WAITING'),
    ('LOT-0004', 'R-LOGIC', 1, 'WAITING'),
    ('LOT-0005', 'R-LOGIC', 1, 'WAITING'),
    ('LOT-0006', 'R-LOGIC', 1, 'WAITING')
    on conflict (lot_id) do nothing;
