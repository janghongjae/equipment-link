package io.github.hjjang.equipmentlink.host;

import io.github.hjjang.equipmentlink.host.model.Lot;
import io.github.hjjang.equipmentlink.host.model.LotStatus;
import io.github.hjjang.equipmentlink.host.model.RouteStep;
import io.github.hjjang.equipmentlink.host.model.StepResult;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.dao.DuplicateKeyException;
import java.util.Set;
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

    /**
     * 멈춰 선 Lot 을 같은 스텝부터 다시 태운다.
     *
     * <p>이상이 해소되어 그대로 이어가도 되는 경우다.
     */
    public void retryStep(String lotId){
        transactions.executeWithoutResult(status -> {
            Lot held = requireHeld(lotId);
            lots.closeStep(lotId, StepResult.ABORTED);
            lots.moveLot(lotId, held.currentStep(), LotStatus.WAITING);
        });
    }

    /**
     * 앞선 스텝으로 되돌려 다시 지나게 한다.
     *
     * <p>이번 스텝에서 틀어진 것이 앞 공정을 다시 해야 바로잡히는 경우다.
     * 되돌아간 자리부터의 이력은 새로 쌓이므로, 같은 스텝이 여러 번 찍힌다.
     */
    public void reworkTo(String lotId, int stepNo){
        transactions.executeWithoutResult(status -> {
            Lot held = requireHeld(lotId);
            if (stepNo < 1 || stepNo > held.currentStep()) {
                throw new TrackingException("[TRACK] 되돌릴 수 없는 자리다. lotId=%s, 지금=%d, 요청=%d"
                        .formatted(lotId, held.currentStep(), stepNo));
            }
            lots.closeStep(lotId, StepResult.ABORTED);
            lots.moveLot(lotId, stepNo, LotStatus.WAITING);
        });
    }

    /** 더 진행하지 않기로 한다. 되돌릴 수 없다. */
    public void scrap(String lotId){
        transactions.executeWithoutResult(status -> {
            Lot held = requireHeld(lotId);
            lots.closeStep(lotId, StepResult.ABORTED);
            lots.moveLot(lotId, held.currentStep(), LotStatus.SCRAPPED);
        });
    }

    /**
     * 멈춰 선 Lot 인지 확인한다.
     *
     * <p>멈추지 않은 Lot 에 이 길을 쓰면 돌고 있는 공정을 가로채게 된다.
     * 흐름을 사람이 바꾸는 것은 멈춰 세운 뒤에만 할 수 있다.
     */
    private Lot requireHeld(String lotId){
        Lot lot = lots.findLot(lotId);
        if (lot == null) {
            throw new TrackingException("[TRACK] 모르는 Lot 이다. lotId=%s".formatted(lotId));
        }
        if (lot.status() != LotStatus.HOLD) {
            throw new TrackingException("[TRACK] 멈춰 선 Lot 이 아니다. lotId=%s, status=%s"
                    .formatted(lotId, lot.status()));
        }
        return lot;
    }

    /**
     * 장비에 다시 붙은 뒤, 호스트 기록과 장비의 실제 상태를 맞춰 본다.
     *
     * <p>장비가 전원을 다시 받으면 돌리던 것을 기억하지 못한다. 그런데 호스트에는
     * 열린 이력이 남아 있어, 영영 오지 않을 완료 보고를 기다리게 된다.
     * 그 Lot 과 그 챔버가 함께 묶여 라인에서 빠진다.
     *
     * <p>그래서 장비가 모른다고 한 Lot 은 스텝을 중단으로 닫고 멈춰 세운다.
     * 웨이퍼는 아직 챔버 안에 있을 수도 있으므로, 어떻게 할지는 사람이 정한다.
     */
    @Override
    public void onReconnected(String equipmentId, Set<String> runningLots){
        transactions.executeWithoutResult(status -> {
            for (String lotId : lots.runningLotsOn(equipmentId)) {
                if (runningLots.contains(lotId)) {
                    continue;
                }
                lots.closeStep(lotId, StepResult.ABORTED);
                Lot orphan = lots.findLot(lotId);
                if (orphan != null) {
                    lots.moveLot(lotId, orphan.currentStep(), LotStatus.HOLD);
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
        try {
            lots.openStep(lotId, step.stepNo(), equipmentId, chamberId, step.recipeId());
        } catch (DuplicateKeyException e) {
            // 같은 Lot 을 두 곳에 태우려 한 것이다. 앞서 본 상태 검사를 지나왔더라도
            // 바로 뒤에서 다른 지시가 먼저 자리를 잡으면 여기서 걸린다.
            throw new TrackingException("[TRACK] 이미 어딘가에서 돌고 있는 Lot 이다. lotId=%s".formatted(lotId));
        }
        lots.moveLot(lotId, lot.currentStep(), LotStatus.RUNNING);
        return new OpenedStep(lotId, lot.currentStep(), step.recipeId());
    }

    /**
     * 장비에 넘긴다. 넘기지 못하면 열어 둔 기록을 되돌린다.
     *
     * <p>장비를 찾는 일까지 되돌리기 범위 안에 둔다. 붙어 있지 않거나 끊긴 장비를 만나는 것도
     * 넘기기에 실패한 것이고, 그때 기록만 남아 있으면 그 Lot 과 챔버가 영영 묶인다.
     */
    private void handOver(OpenedStep opened, String equipmentId, String chamberId){
        try {
            EquipmentLink link = equipments.linkOf(equipmentId);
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
        // 멈춰 세워 둔 Lot 은 공정이 끝났더라도 사람이 풀기 전에는 다음 자리로 보내지 않는다.
        // 챔버는 비워 주되(이력은 닫혔다) 흐름은 그 자리에 세워 둔다.
        if (lot.status() == LotStatus.HOLD) {
            return;
        }
        int next = lot.currentStep() + 1;
        lots.moveLot(lotId, next, next > lots.lastStep(lot.routeId()) ? LotStatus.DONE : LotStatus.WAITING);
    }

    /** 기록까지 끝내고 장비에 넘기기 직전의 상태. */
    private record OpenedStep(String lotId, int stepNo, String recipeId) {
    }
}
