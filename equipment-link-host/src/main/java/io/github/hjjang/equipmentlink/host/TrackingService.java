package io.github.hjjang.equipmentlink.host;

import io.github.hjjang.equipmentlink.host.model.Lot;
import io.github.hjjang.equipmentlink.host.model.LotStatus;
import io.github.hjjang.equipmentlink.host.model.RouteStep;
import io.github.hjjang.equipmentlink.host.model.StepResult;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.stereotype.Service;
import org.springframework.transaction.support.TransactionTemplate;

/**
 * Lot 을 장비에 태우고, 끝나면 다음 자리로 보낸다.
 *
 * <p>진척의 원본은 호스트 기록이다. 장비가 보내는 보고는 "이런 일이 있었다"는 통보일 뿐이고,
 * Lot 이 어느 스텝에 있는지는 이 쪽 표만이 답한다. 장비 상태로 진척을 추론하기 시작하면
 * 통신이 한 번 끊길 때 전부 무너진다.
 *
 * <p>장비에 명령을 보내는 일은 트랜잭션 밖에서 한다. 공정이 짧으면 완료 보고가
 * 투입 기록이 커밋되기도 전에 돌아올 수 있고, 그러면 보고를 받은 쪽이 열린 이력을 찾지 못한다.
 * 그래서 기록을 먼저 확정하고 명령을 보내며, 장비가 받아들이지 않으면 기록을 되돌린다.
 *
 * @author hjjang
 */
@Service
public class TrackingService implements EquipmentFeed {

    @Autowired
    private LotRepository lots;

    @Autowired
    private EquipmentRegistry equipments;

    @Autowired
    private TransactionTemplate transactions;

    /** 흐름에 Lot 을 하나 올린다. */
    public void createLot(String lotId, String routeId){
        transactions.executeWithoutResult(status -> lots.createLot(lotId, routeId));
    }

    /** 지정한 Lot 을 장비에 태운다. */
    public void trackIn(String lotId, String equipmentId, String chamberId){
        OpenedStep opened = transactions.execute(status -> openStep(lotId, equipmentId, chamberId));
        handOver(opened, equipmentId, chamberId);
    }

    /**
     * 기다리는 Lot 중 하나를 집어 태운다.
     *
     * @return 태운 Lot. 기다리는 것이 없으면 null 이다.
     */
    public String dispatchNext(String equipmentId, String chamberId){
        OpenedStep opened = transactions.execute(status -> {
            String waiting = lots.claimWaitingLot();
            return waiting == null ? null : openStep(waiting, equipmentId, chamberId);
        });
        if (opened == null) {
            return null;
        }
        handOver(opened, equipmentId, chamberId);
        return opened.lotId();
    }

    /** 스텝을 닫고 Lot 을 다음 자리로 보낸다. */
    public void trackOut(String lotId, StepResult result){
        transactions.executeWithoutResult(status -> closeStep(lotId, result));
    }

    /**
     * 장비가 알려 온 일을 받는다.
     *
     * <p>받은 사실은 먼저 따로 남긴다. 뒤이은 처리가 실패하더라도 무엇이 왔었는지는 잃지 않아야
     * 나중에 되짚을 수 있다.
     */
    @Override
    public void onEvent(EquipmentEvent event){
        transactions.executeWithoutResult(status -> lots.saveEventReport(
                event.equipmentId(), event.eventId(), event.chamberId(), event.lotId(), event.raw()));
        switch (event.kind()) {
            case PROCESSING_COMPLETED -> trackOut(event.lotId(), StepResult.COMPLETED);
            case PROCESSING_STOPPED -> trackOut(event.lotId(), StepResult.STOPPED);
            default -> {
            }
        }
    }

    /**
     * 장비에 이상이 걸리면 그 장비에서 돌던 Lot 을 그 자리에 멈춰 세운다.
     *
     * <p>이력은 닫지 않는다. Lot 은 아직 챔버 안에 있고, 꺼내지도 끝내지도 않은 상태다.
     * 무엇을 할지는 사람이 정한다.
     */
    @Override
    public void onAlarm(EquipmentAlarm alarm){
        transactions.executeWithoutResult(status -> {
            lots.saveAlarm(alarm.equipmentId(), alarm.alarmId(), alarm.text(), alarm.raised());
            if (!alarm.raised()) {
                return;
            }
            for (String lotId : lots.runningLotsOn(alarm.equipmentId())) {
                Lot held = lots.findLot(lotId);
                if (held != null) {
                    lots.moveLot(lotId, held.currentStep(), LotStatus.HOLD);
                }
            }
        });
    }

    private OpenedStep openStep(String lotId, String equipmentId, String chamberId){
        Lot lot = lots.findLot(lotId);
        if (lot == null) {
            throw new TrackingException("[TRACK] 모르는 Lot 이다. lotId=%s".formatted(lotId));
        }
        if (lot.status() != LotStatus.WAITING) {
            throw new TrackingException("[TRACK] 지금 태울 수 있는 Lot 이 아니다. lotId=%s, status=%s"
                    .formatted(lotId, lot.status()));
        }
        RouteStep step = lots.findStep(lot.routeId(), lot.currentStep());
        if (step == null) {
            throw new TrackingException("[TRACK] 흐름에 없는 스텝이다. lotId=%s, step=%d"
                    .formatted(lotId, lot.currentStep()));
        }
        lots.openStep(lotId, step.stepNo(), equipmentId, chamberId, step.recipeId());
        lots.moveLot(lotId, lot.currentStep(), LotStatus.RUNNING);
        return new OpenedStep(lotId, lot.currentStep(), step.recipeId());
    }

    private void handOver(OpenedStep opened, String equipmentId, String chamberId){
        EquipmentLink link = equipments.linkOf(equipmentId);
        try {
            link.selectRecipe(chamberId, opened.recipeId());
            link.startLot(chamberId, opened.lotId());
        } catch (RuntimeException e) {
            transactions.executeWithoutResult(status -> {
                lots.discardOpenStep(opened.lotId());
                lots.moveLot(opened.lotId(), opened.stepNo(), LotStatus.WAITING);
            });
            throw e;
        }
    }

    private void closeStep(String lotId, StepResult result){
        Lot lot = lots.findLot(lotId);
        if (lot == null) {
            return;
        }
        if (!lots.closeStep(lotId, result)) {
            return;
        }
        if (result == StepResult.STOPPED) {
            lots.moveLot(lotId, lot.currentStep(), LotStatus.HOLD);
            return;
        }
        int next = lot.currentStep() + 1;
        lots.moveLot(lotId, next, next > lots.lastStep(lot.routeId()) ? LotStatus.DONE : LotStatus.WAITING);
    }

    /** 기록까지 끝내고 장비에 넘기기 직전의 상태. */
    private record OpenedStep(String lotId, int stepNo, String recipeId) {
    }
}
