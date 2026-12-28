package io.github.hjjang.equipmentlink.host;

import io.github.hjjang.equipmentlink.simulator.EquipmentCatalog;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;

import static org.assertj.core.api.Assertions.assertThat;

/**
 * 호스트가 들고 있는 번호표가 실제 장비의 것과 같은지 확인한다.
 *
 * <p>호스트는 벤더 문서를 보고 번호를 적어 둘 뿐, 장비에 물어보지 않는다.
 * 둘이 어긋나면 리포트 정의부터 거절당하거나 받아 놓고도 엉뚱하게 읽는데,
 * 어느 쪽이든 현장에서는 "이벤트가 안 온다"로만 보여 원인을 찾기 어렵다.
 *
 * @author hjjang
 */
class EquipmentProfileTest {

    @Test
    @DisplayName("ETCH-200 번호표가 그 장비가 실제로 내놓는 번호와 맞는다")
    void profileMatchesEquipmentCatalog(){
        EquipmentProfile declared = new EquipmentProfile(
                EquipmentCatalog.CHAMBER_ID,
                EquipmentCatalog.LOT_ID,
                EquipmentCatalog.RECIPE_ID,
                EquipmentCatalog.PROCESSING_STATE,
                EquipmentCatalog.RUNNING_CHAMBER_COUNT,
                EquipmentCatalog.RUNNING_LOTS,
                EquipmentCatalog.SPOOLED_COUNT,
                EquipmentCatalog.RECIPE_SELECTED,
                EquipmentCatalog.PROCESSING_STARTED,
                EquipmentCatalog.PROCESSING_COMPLETED,
                EquipmentCatalog.PROCESSING_STOPPED);

        assertThat(EquipmentProfile.etch200()).isEqualTo(declared);
    }
}
