package io.metertwin.core.model;

import gurux.dlms.enums.ErrorCode;
import lombok.Getter;

@Getter
public enum ItemFaultMode {
    NONE("正常返回", null),
    OBJECT_UNDEFINED("UndefinedObject", ErrorCode.UNDEFINED_OBJECT),
    READ_WRITE_DENIED("ReadWriteDenied", ErrorCode.READ_WRITE_DENIED),
    HARDWARE_FAULT("HardwareFault", ErrorCode.HARDWARE_FAULT),
    TEMPORARY_FAILURE("TemporaryFailure", ErrorCode.TEMPORARY_FAILURE),
    OBJECT_UNAVAILABLE("ObjectUnavailable", ErrorCode.UNAVAILABLE_OBJECT),
    TYPE_UNMATCHED("TypeUnmatched", ErrorCode.UNMATCHED_TYPE),
    TIMEOUT("仅此项超时", null),
    DELAY("延迟响应", null),
    WRONG_TYPE("类型错配", null);

    private final String label;
    private final ErrorCode dlmsError;

    ItemFaultMode(String label, ErrorCode dlmsError) {
        this.label = label;
        this.dlmsError = dlmsError;
    }
}
