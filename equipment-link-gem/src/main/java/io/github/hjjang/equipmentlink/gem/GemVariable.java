package io.github.hjjang.equipmentlink.gem;

import io.github.hjjang.equipmentlink.secs2.SecsItem;

import java.util.function.Supplier;

/**
 * 장비가 바깥에 내놓는 값 하나. 상태 변수(SV)와 데이터 변수(DV)가 모두 이 모양이다.
 *
 * <p>값을 담아 두지 않고 읽어 오는 경로를 들고 있다.
 * 이벤트 보고에 실리는 것은 등록 시점이 아니라 <b>보고가 일어난 그 순간</b>의 값이어야 하기 때문이다.
 *
 * <p>이름과 단위는 호스트가 S1F11로 물어볼 때 쓴다.
 * 호스트는 변수 번호만으로는 그 값이 무엇인지 알 수 없어, 사람이 읽을 수 있는 이름을 따로 받아 간다.
 *
 * @author hjjang
 */
public final class GemVariable {

    private final long id;
    private final String name;
    private final String units;
    private final Supplier<SecsItem> source;

    private GemVariable(long id, String name, String units, Supplier<SecsItem> source){
        this.id = id;
        this.name = name;
        this.units = units;
        this.source = source;
    }

    /** 읽을 때마다 값이 달라지는 변수. 처리 중인 Lot 번호나 챔버 온도가 여기에 해당한다. */
    public static GemVariable of(long id, String name, String units, Supplier<SecsItem> source){
        return new GemVariable(id, name, units, source);
    }

    /** 값이 바뀌지 않는 변수. */
    public static GemVariable fixed(long id, String name, String units, SecsItem value){
        return new GemVariable(id, name, units, () -> value);
    }

    /** 이름과 단위만 아는 변수. S1F12로 받아 온 설명을 담는 데 쓴다. */
    public static GemVariable describing(long id, String name, String units){
        return new GemVariable(id, name, units, SecsItem::list);
    }

    public long id(){
        return id;
    }

    public String name(){
        return name;
    }

    public String units(){
        return units;
    }

    public SecsItem read(){
        return source.get();
    }
}
