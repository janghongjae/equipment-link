package io.github.hjjang.equipmentlink.gem;

import io.github.hjjang.equipmentlink.secs2.SecsItem;

import java.util.List;
import java.util.Map;

/**
 * 장비가 보내온 이벤트 보고 하나.
 *
 * <p>전선 위에는 변수 번호가 실리지 않는다. 호스트가 리포트를 정의할 때 정해 둔 차례대로
 * 값만 줄지어 온다. 보낼 때마다 번호를 함께 싣는 것은 낭비이고, 이미 합의된 내용이기 때문이다.
 *
 * <p>그래서 {@code reports} 는 받은 그대로의 모양이고, {@code values} 는 호스트가
 * 자기가 정의한 내용과 맞춰 풀어낸 결과다. 둘 다 두는 이유는, 호스트가 정의하지 않은 리포트가
 * 섞여 와도 원본을 잃지 않기 위해서다.
 *
 * @param eventId 무슨 일이 일어났는지를 가리키는 번호(CEID)
 * @param reports 리포트 번호별로 받은 값의 차례
 * @param values  변수 번호로 풀어낸 값
 * @author hjjang
 */
public record GemEventReport(long eventId,
                             Map<Long, List<SecsItem>> reports,
                             Map<Long, SecsItem> values) {

    /** 정의해 두지 않은 변수를 물으면 null 이다. */
    public SecsItem valueOf(long variableId){
        return values.get(variableId);
    }
}
