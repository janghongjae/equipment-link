package io.github.hjjang.equipmentlink.host;

import io.github.hjjang.equipmentlink.host.model.LotHistory;
import io.github.hjjang.equipmentlink.host.model.WipCount;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.http.HttpStatus;
import org.springframework.http.ResponseEntity;
import org.springframework.web.bind.annotation.ExceptionHandler;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RequestParam;
import org.springframework.web.bind.annotation.RestController;

import java.util.List;
import java.util.Map;

/**
 * 라인을 들여다보고 지시를 내리는 창구.
 *
 * @author hjjang
 */
@RestController
@RequestMapping("/api")
public class TrackingController {

    @Autowired
    private TrackingService tracking;

    @Autowired
    private LotRepository lots;

    @PostMapping("/lots")
    public ResponseEntity<Void> createLot(@RequestParam String lotId, @RequestParam String routeId){
        tracking.createLot(lotId, routeId);
        return ResponseEntity.status(HttpStatus.CREATED).build();
    }

    @PostMapping("/lots/{lotId}/track-in")
    public ResponseEntity<Void> trackIn(@PathVariable String lotId,
                                        @RequestParam String equipmentId,
                                        @RequestParam String chamberId){
        tracking.trackIn(lotId, equipmentId, chamberId);
        return ResponseEntity.accepted().build();
    }

    /** 기다리는 Lot 이 없으면 태울 것이 없다는 뜻으로 204 를 준다. */
    @PostMapping("/equipments/{equipmentId}/chambers/{chamberId}/dispatch")
    public ResponseEntity<Map<String, String>> dispatch(@PathVariable String equipmentId,
                                                        @PathVariable String chamberId){
        String lotId = tracking.dispatchNext(equipmentId, chamberId);
        if (lotId == null) {
            return ResponseEntity.noContent().build();
        }
        return ResponseEntity.ok(Map.of("lotId", lotId));
    }

    /** 멈춰 선 Lot 을 같은 스텝부터 다시 태운다. */
    @PostMapping("/lots/{lotId}/retry")
    public ResponseEntity<Void> retryStep(@PathVariable String lotId){
        tracking.retryStep(lotId);
        return ResponseEntity.accepted().build();
    }

    /** 앞선 스텝으로 되돌린다. */
    @PostMapping("/lots/{lotId}/rework")
    public ResponseEntity<Void> reworkTo(@PathVariable String lotId, @RequestParam int stepNo){
        tracking.reworkTo(lotId, stepNo);
        return ResponseEntity.accepted().build();
    }

    /** 더 진행하지 않는다. */
    @PostMapping("/lots/{lotId}/scrap")
    public ResponseEntity<Void> scrap(@PathVariable String lotId){
        tracking.scrap(lotId);
        return ResponseEntity.accepted().build();
    }

    @GetMapping("/lots/{lotId}/history")
    public List<LotHistory> historyOf(@PathVariable String lotId){
        return lots.historyOf(lotId);
    }

    @GetMapping("/routes/{routeId}/wip")
    public List<WipCount> wip(@PathVariable String routeId){
        return lots.wip(routeId);
    }

    @ExceptionHandler(TrackingException.class)
    public ResponseEntity<Map<String, String>> onTrackingFailure(TrackingException e){
        return ResponseEntity.status(HttpStatus.CONFLICT).body(Map.of("message", e.getMessage()));
    }
}
