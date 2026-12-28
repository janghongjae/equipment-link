package io.github.hjjang.equipmentlink.gem;

import io.github.hjjang.equipmentlink.secs2.SecsItem;

/**
 * 통신을 확립할 때 서로 주고받는 상대의 신원. 모델명(MDLN)과 소프트웨어 판번호(SOFTREV)다.
 *
 * <p>같은 모델이라도 판번호에 따라 지원하는 메시지가 달라지므로,
 * 호스트는 이 값을 보고 어느 범위까지 쓸 수 있는지 판단한다.
 *
 * @author hjjang
 */
public record GemIdentity(String modelName, String softwareRevision) {

    /** S1F2·S1F13·S1F14 가 공통으로 쓰는 표현으로 바꾼다. */
    public SecsItem asItem(){
        return SecsItem.list(SecsItem.ascii(modelName), SecsItem.ascii(softwareRevision));
    }

    public static GemIdentity from(SecsItem item){
        if (item.size() != 2) {
            throw new GemException("[GEM] 신원은 모델명과 판번호 두 항목이어야 한다. size=%d".formatted(item.size()));
        }
        return new GemIdentity(item.item(0).asAscii(), item.item(1).asAscii());
    }
}
