package io.github.hjjang.equipmentlink.host.model;

import java.time.Instant;

/**
 * 공정을 지나는 작업 단위.
 *
 * @author hjjang
 */
public record Lot(String lotId,
                  String routeId,
                  int currentStep,
                  LotStatus status,
                  Instant createdAt,
                  Instant updatedAt) {
}
