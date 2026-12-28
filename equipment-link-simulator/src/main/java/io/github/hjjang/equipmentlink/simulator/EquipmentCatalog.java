package io.github.hjjang.equipmentlink.simulator;

/**
 * 이 가상 장비가 바깥에 공개하는 변수와 이벤트의 번호.
 *
 * <p>호스트는 이 번호들로만 장비와 이야기한다. 어떤 값을 묶어 받을지, 어떤 일이 일어났을 때
 * 받을지를 모두 번호로 지정하므로, 양쪽이 같은 표를 보고 있어야 한다.
 * 실제 현장에서는 장비 벤더가 제공하는 문서가 이 표에 해당한다.
 *
 * @author hjjang
 */
public final class EquipmentCatalog {

    /**
     * 이벤트와 함께 실려 올 때만 뜻이 있는 값들.
     * 그냥 물어보면 마지막 이벤트의 맥락이 돌아온다.
     */
    public static final long CHAMBER_ID = 101;
    public static final long LOT_ID = 102;
    public static final long RECIPE_ID = 103;
    public static final long PROCESSING_STATE = 104;

    /** 언제 물어도 뜻이 있는 값. */
    public static final long RUNNING_CHAMBER_COUNT = 201;
    /** 지금 이 장비가 들고 있는 Lot. 쉼표로 나열하며, 없으면 빈 값이다. */
    public static final long RUNNING_LOTS = 202;
    /** 아직 호스트에 전하지 못하고 쌓아 둔 보고의 수. */
    public static final long SPOOLED_COUNT = 203;

    public static final long RECIPE_SELECTED = 5001;
    public static final long PROCESSING_STARTED = 5002;
    public static final long PROCESSING_COMPLETED = 5003;
    public static final long PROCESSING_STOPPED = 5004;

    /**
     * 이 장비가 낼 수 있는 이상.
     *
     * <p>앞의 둘은 걸리면 돌던 공정이 멈춘다. 마지막은 알리기만 하고 공정은 이어진다.
     * 이상마다 무게가 다르고, 그 무게는 장비가 정한다.
     */
    public static final long CHAMBER_OVER_TEMPERATURE = 7001;
    public static final long VACUUM_LOST = 7002;
    public static final long COOLANT_LEVEL_LOW = 7003;

    private EquipmentCatalog(){
    }
}
