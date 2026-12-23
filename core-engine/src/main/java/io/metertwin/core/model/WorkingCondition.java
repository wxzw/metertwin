package io.metertwin.core.model;

import lombok.Getter;

@Getter
public enum WorkingCondition {
    NORMAL("正常运行", "按所选画像实时走字与波动", "NORMAL"),
    OVERVOLT("A相过压 262V", "L1 升至 262.4V，置过压告警位", "ELECTRICAL"),
    UNDERVOLT("A相欠压 148V", "L1 跌至 148.2V，功率联动下降", "ELECTRICAL"),
    LOSS_VOLTAGE("A相失压 0V", "L1 失压为 0V，电流归零", "ELECTRICAL"),
    IMBALANCE("三相电流不平衡", "L1 过载、L2/L3 极低，诱导不平衡告警", "ELECTRICAL"),
    PAUSED("电表停走 0增量", "冻结表码不再走字，诱导连续0电量告警", "VEE"),
    REVERSE("读数倒走", "每次抄读总电量倒退 2.5 kWh，诱导倒走告警", "VEE"),
    JUMP_UP("读数突增 +50000", "表码突增 50,000 kWh，诱导突增告警", "VEE"),
    LP_GAP("负荷曲线缺数 02:00-04:00", "故意剔除今日 02:00~04:00 负荷曲线点，用于测试 HES completeness check & automatic backfill", "VEE"),
    SLOW_RESPONSE("弱网慢响应 2.5s", "所有抄读异步延迟 2500ms（不阻塞心跳）", "COMM"),
    TIMEOUT("业务抄读超时", "丢弃下行 DLMS 指令，保持 TCP 与心跳在线", "COMM"),
    HARDWARE_FAULT("整表硬件故障", "所有随抄返回 HARDWARE_FAULT 错误码", "COMM");

    private final String label;
    private final String description;
    private final String category;

    WorkingCondition(String label, String description, String category) {
        this.label = label;
        this.description = description;
        this.category = category;
    }
}
