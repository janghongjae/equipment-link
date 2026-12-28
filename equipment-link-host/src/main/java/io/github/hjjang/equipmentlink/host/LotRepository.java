package io.github.hjjang.equipmentlink.host;

import io.github.hjjang.equipmentlink.host.model.Lot;
import io.github.hjjang.equipmentlink.host.model.LotHistory;
import io.github.hjjang.equipmentlink.host.model.LotStatus;
import io.github.hjjang.equipmentlink.host.model.RouteStep;
import io.github.hjjang.equipmentlink.host.model.StepResult;
import io.github.hjjang.equipmentlink.host.model.WipCount;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.jdbc.core.simple.JdbcClient;
import org.springframework.stereotype.Repository;

import java.sql.ResultSet;
import java.sql.SQLException;
import java.sql.Timestamp;
import java.time.Instant;
import java.util.List;

/**
 * Lot·흐름·이력을 읽고 쓰는 자리.
 *
 * <p>질의를 감추지 않고 그대로 둔다. 어디에 어떤 색인이 쓰이는지, 어떤 잠금이 걸리는지가
 * 이 계층의 핵심이고, 그것이 보이지 않으면 라인이 멈췄을 때 원인을 좁힐 수 없다.
 *
 * @author hjjang
 */
@Repository
public class LotRepository {

    @Autowired
    private JdbcClient db;

    public Lot findLot(String lotId){
        return db.sql("""
                        select lot_id, route_id, current_step, status, created_at, updated_at
                          from lot
                         where lot_id = :lotId
                        """)
                .param("lotId", lotId)
                .query(LotRepository::toLot)
                .optional()
                .orElse(null);
    }

    public RouteStep findStep(String routeId, int stepNo){
        return db.sql("""
                        select route_id, step_no, step_name, recipe_id
                          from route_step
                         where route_id = :routeId and step_no = :stepNo
                        """)
                .param("routeId", routeId)
                .param("stepNo", stepNo)
                .query((rs, row) -> new RouteStep(rs.getString("route_id"), rs.getInt("step_no"),
                        rs.getString("step_name"), rs.getString("recipe_id")))
                .optional()
                .orElse(null);
    }

    public int lastStep(String routeId){
        return db.sql("select coalesce(max(step_no), 0) from route_step where route_id = :routeId")
                .param("routeId", routeId)
                .query(Integer.class)
                .single();
    }

    /**
     * 대기 중인 Lot 하나를 집어 온다. 오래 기다린 차례다.
     *
     * <p>{@code for update skip locked} 로 잡는다. 여러 장비가 동시에 집으러 와도 같은 Lot 을
     * 두 번 집지 않고, 남이 잡고 있는 행 앞에서 줄 서서 기다리지도 않는다.
     * 호출하는 쪽이 트랜잭션을 열어 둬야 잠금이 유지된다.
     */
    public String claimWaitingLot(){
        return db.sql("""
                        select lot_id
                          from lot
                         where status = 'WAITING'
                         order by updated_at
                         limit 1
                           for update skip locked
                        """)
                .query(String.class)
                .optional()
                .orElse(null);
    }

    /**
     * 스텝을 연다. 같은 Lot 에 열린 이력이 이미 있으면 부분 유일 색인이 막는다.
     *
     * @throws org.springframework.dao.DuplicateKeyException 같은 Lot 이 이미 어딘가에서 돌고 있는 경우
     */
    public void openStep(String lotId, int stepNo, String equipmentId, String chamberId, String recipeId){
        db.sql("""
                        insert into lot_history (lot_id, step_no, equipment_id, chamber_id, recipe_id)
                        values (:lotId, :stepNo, :equipmentId, :chamberId, :recipeId)
                        """)
                .param("lotId", lotId)
                .param("stepNo", stepNo)
                .param("equipmentId", equipmentId)
                .param("chamberId", chamberId)
                .param("recipeId", recipeId)
                .update();
    }

    /** @return 닫을 이력이 있었는지. 없으면 이미 닫혔거나 호스트가 모르는 진행이다. */
    public boolean closeStep(String lotId, StepResult result){
        return db.sql("""
                        update lot_history
                           set tracked_out = now(), result = :result
                         where lot_id = :lotId and tracked_out is null
                        """)
                .param("lotId", lotId)
                .param("result", result.name())
                .update() > 0;
    }

    /** 열어 둔 스텝을 없던 일로 돌린다. 장비가 명령을 받아들이지 않아 시작되지 못한 경우다. */
    public void discardOpenStep(String lotId){
        db.sql("delete from lot_history where lot_id = :lotId and tracked_out is null")
                .param("lotId", lotId)
                .update();
    }

    public void moveLot(String lotId, int stepNo, LotStatus status){
        db.sql("""
                        update lot
                           set current_step = :stepNo, status = :status, updated_at = now()
                         where lot_id = :lotId
                        """)
                .param("lotId", lotId)
                .param("stepNo", stepNo)
                .param("status", status.name())
                .update();
    }

    public void createLot(String lotId, String routeId){
        db.sql("insert into lot (lot_id, route_id, current_step, status) values (:lotId, :routeId, 1, 'WAITING')")
                .param("lotId", lotId)
                .param("routeId", routeId)
                .update();
    }

    public List<LotHistory> historyOf(String lotId){
        return db.sql("""
                        select history_id, lot_id, step_no, equipment_id, chamber_id, recipe_id,
                               tracked_in, tracked_out, result
                          from lot_history
                         where lot_id = :lotId
                         order by step_no, history_id
                        """)
                .param("lotId", lotId)
                .query((rs, row) -> new LotHistory(rs.getLong("history_id"), rs.getString("lot_id"),
                        rs.getInt("step_no"), rs.getString("equipment_id"), rs.getString("chamber_id"),
                        rs.getString("recipe_id"), instant(rs, "tracked_in"), instant(rs, "tracked_out"),
                        rs.getString("result")))
                .list();
    }

    /**
     * 스텝별로 쌓인 물량.
     *
     * <p>흐름 정의를 왼쪽에 두고 Lot 을 붙인다. 아무도 서 있지 않은 스텝도 0으로 보여야
     * 어디가 비었는지 알 수 있기 때문이다.
     */
    public List<WipCount> wip(String routeId){
        return db.sql("""
                        select s.step_no,
                               s.step_name,
                               count(*) filter (where l.status = 'WAITING') as waiting,
                               count(*) filter (where l.status = 'RUNNING') as running
                          from route_step s
                          left join lot l on l.route_id = s.route_id and l.current_step = s.step_no
                         where s.route_id = :routeId
                         group by s.step_no, s.step_name
                         order by s.step_no
                        """)
                .param("routeId", routeId)
                .query((rs, row) -> new WipCount(rs.getInt("step_no"), rs.getString("step_name"),
                        rs.getInt("waiting"), rs.getInt("running")))
                .list();
    }

    public void saveEventReport(String equipmentId, long eventId, String chamberId, String lotId, String body){
        db.sql("""
                        insert into event_report (equipment_id, event_id, chamber_id, lot_id, body)
                        values (:equipmentId, :eventId, :chamberId, :lotId, :body)
                        """)
                .param("equipmentId", equipmentId)
                .param("eventId", eventId)
                .param("chamberId", chamberId)
                .param("lotId", lotId)
                .param("body", body)
                .update();
    }

    /** 그 장비에서 지금 돌고 있는 챔버. 비어 있는 자리를 가리려면 이 목록의 여집합을 보면 된다. */
    public List<String> busyChambersOn(String equipmentId){
        return db.sql("select chamber_id from lot_history where equipment_id = :equipmentId and tracked_out is null")
                .param("equipmentId", equipmentId)
                .query(String.class)
                .list();
    }

    public void saveAlarm(String equipmentId, long alarmId, String text, boolean raised){
        db.sql("""
                        insert into alarm_history (equipment_id, alarm_id, alarm_text, raised)
                        values (:equipmentId, :alarmId, :text, :raised)
                        """)
                .param("equipmentId", equipmentId)
                .param("alarmId", alarmId)
                .param("text", text)
                .param("raised", raised)
                .update();
    }

    /** 그 장비에서 지금 돌고 있는 Lot. 닫히지 않은 이력이 곧 진행 중이라는 뜻이다. */
    public List<String> runningLotsOn(String equipmentId){
        return db.sql("select lot_id from lot_history where equipment_id = :equipmentId and tracked_out is null")
                .param("equipmentId", equipmentId)
                .query(String.class)
                .list();
    }

    public int countAlarms(String equipmentId){
        return db.sql("select count(*) from alarm_history where equipment_id = :equipmentId")
                .param("equipmentId", equipmentId)
                .query(Integer.class)
                .single();
    }

    public int countEventReports(String lotId){
        return db.sql("select count(*) from event_report where lot_id = :lotId")
                .param("lotId", lotId)
                .query(Integer.class)
                .single();
    }

    private static Lot toLot(ResultSet rs, int row) throws SQLException {
        return new Lot(rs.getString("lot_id"), rs.getString("route_id"), rs.getInt("current_step"),
                LotStatus.valueOf(rs.getString("status")), instant(rs, "created_at"), instant(rs, "updated_at"));
    }

    private static Instant instant(ResultSet rs, String column) throws SQLException {
        Timestamp at = rs.getTimestamp(column);
        return at == null ? null : at.toInstant();
    }
}
