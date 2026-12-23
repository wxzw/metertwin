package io.metertwin.core.protocol.dlms;

import io.metertwin.core.dialect.TransportDialectCodec;
import io.metertwin.core.model.AuthLevel;
import io.metertwin.core.model.CaptureObjectDef;
import io.metertwin.core.model.ImageTransferState;
import io.metertwin.core.model.MeterProfile;
import io.metertwin.core.model.PrepayState;
import io.metertwin.core.model.VirtualMeterRuntime;
import io.metertwin.core.service.CommandLedgerService;
import io.metertwin.core.sim.MeterSimulationService;
import io.metertwin.core.sim.ProfileDataService;
import io.metertwin.core.sim.VirtualClockService;
import io.metertwin.core.spi.EventPushPayload;
import io.metertwin.core.spi.FrameReply;
import io.metertwin.core.spi.ProtocolFamily;
import io.metertwin.core.spi.ProtocolSession;
import java.util.Optional;
import gurux.dlms.ConnectionState;
import gurux.dlms.GXBitString;
import gurux.dlms.GXDLMSClient;
import gurux.dlms.GXDLMSConnectionEventArgs;
import gurux.dlms.GXDateTime;
import gurux.dlms.GXEnum;
import gurux.dlms.GXUInt16;
import gurux.dlms.GXUInt32;
import gurux.dlms.GXUInt8;
import gurux.dlms.ValueEventArgs;
import gurux.dlms.enums.AccessMode;
import gurux.dlms.enums.Authentication;
import gurux.dlms.enums.Conformance;
import gurux.dlms.enums.DataType;
import gurux.dlms.enums.ErrorCode;
import gurux.dlms.enums.MethodAccessMode;
import gurux.dlms.enums.ObjectType;
import gurux.dlms.enums.Security;
import gurux.dlms.enums.SourceDiagnostic;
import gurux.dlms.internal.GXCommon;
import gurux.dlms.objects.GXDLMSAccount;
import gurux.dlms.objects.GXDLMSActionSchedule;
import gurux.dlms.objects.GXDLMSActivityCalendar;
import gurux.dlms.objects.GXDLMSAssociationLogicalName;
import gurux.dlms.objects.GXDLMSAutoConnect;
import gurux.dlms.objects.GXDLMSCharge;
import gurux.dlms.objects.GXDLMSClock;
import gurux.dlms.objects.GXDLMSCredit;
import gurux.dlms.objects.GXDLMSData;
import gurux.dlms.objects.GXDLMSDemandRegister;
import gurux.dlms.objects.GXDLMSDisconnectControl;
import gurux.dlms.objects.GXDLMSExtendedRegister;
import gurux.dlms.objects.GXDLMSGprsSetup;
import gurux.dlms.objects.GXDLMSImageTransfer;
import gurux.dlms.objects.GXDLMSLimiter;
import gurux.dlms.objects.GXDLMSNtpSetup;
import gurux.dlms.objects.GXDLMSObject;
import gurux.dlms.objects.GXDLMSProfileGeneric;
import gurux.dlms.objects.GXDLMSPushSetup;
import gurux.dlms.objects.GXDLMSRegister;
import gurux.dlms.objects.GXDLMSRegisterMonitor;
import gurux.dlms.objects.GXDLMSScriptTable;
import gurux.dlms.objects.GXDLMSSecuritySetup;
import gurux.dlms.objects.GXDLMSSpecialDaysTable;
import gurux.dlms.objects.GXDLMSTcpUdpSetup;
import gurux.dlms.objects.GXDLMSTokenGateway;
import gurux.dlms.objects.enums.ControlMode;
import gurux.dlms.objects.enums.ControlState;
import gurux.dlms.objects.enums.SecuritySuite;
import gurux.dlms.objects.enums.TokenDelivery;
import gurux.dlms.objects.enums.TokenStatusCode;
import gurux.dlms.secure.GXDLMSSecureServer2;
import lombok.extern.slf4j.Slf4j;

import java.nio.charset.StandardCharsets;
import java.time.Instant;
import java.time.ZoneId;
import java.time.format.DateTimeFormatter;
import java.util.Arrays;
import java.util.Date;
import java.util.HashMap;
import java.util.Map;

@Slf4j
public class VirtualDlmsServer extends GXDLMSSecureServer2 implements ProtocolSession {

    private static final DateTimeFormatter LOG_TIME_FMT = DateTimeFormatter.ofPattern("yyyy-MM-dd HH:mm:ss")
            .withZone(ZoneId.systemDefault());

    public interface Listener {
        void onLog(String direction, String level, String icon, String summary, String hex);
        void onStateChanged();
    }

    private final String logicalAddr;
    private final MeterProfile profile;
    private final VirtualMeterRuntime runtime;
    private final MeterSimulationService simulationService;
    private final ProfileDataService profileDataService;
    private final java.util.Set<String> dcuWhiteList = java.util.Collections.synchronizedSet(new java.util.LinkedHashSet<>());
    private volatile boolean dcuMode;

    public void setDcuWhiteList(java.util.Collection<String> meters) {
        this.dcuMode = true;
        synchronized (dcuWhiteList) {
            dcuWhiteList.clear();
            if (meters != null) {
                for (String m : meters) {
                    if (m != null && !m.isBlank()) {
                        dcuWhiteList.add(m.trim());
                    }
                }
            }
        }
    }
    private final Listener listener;

    private final GXDLMSClock clock;
    private final GXDLMSDisconnectControl disconnectControl;
    private final GXDLMSData icData0;
    private final GXDLMSData icData1;
    private final GXDLMSData icData2;
    private final GXDLMSSecuritySetup securitySetup;
    private final GXDLMSTokenGateway tokenGateway;
    private final GXDLMSData legacyTokenData = new GXDLMSData("0.0.19.40.0.255");
    private final Map<String, GXDLMSObject> dynamicObjects = new HashMap<>();

    private boolean dropCurrentReply;
    private long pendingDelayMs;
    private long clockOldEpochSecForWrite;

    private static GXDLMSTcpUdpSetup createWrapperSetup() {
        GXDLMSTcpUdpSetup setup = new GXDLMSTcpUdpSetup();
        // Disable Gurux's default 180s inactivity timeout so persistent TCP associations
        // kept alive by HES heartbeats don't silently expire and return D8 02 02.
        setup.setInactivityTimeout(0);
        return setup;
    }

    public VirtualDlmsServer(String logicalAddr, MeterProfile profile, VirtualMeterRuntime runtime, Listener listener) {
        this(logicalAddr, profile, runtime, MeterSimulationService.standalone(), null, listener);
    }

    public VirtualDlmsServer(String logicalAddr, MeterProfile profile, VirtualMeterRuntime runtime,
                             MeterSimulationService simulationService, Listener listener) {
        this(logicalAddr, profile, runtime, simulationService, null, listener);
    }

    public VirtualDlmsServer(String logicalAddr, MeterProfile profile, VirtualMeterRuntime runtime,
                             MeterSimulationService simulationService, ProfileDataService profileDataService,
                             Listener listener) {
        super(new GXDLMSAssociationLogicalName("0.0.40.0.0.255"), createWrapperSetup());
        this.logicalAddr = logicalAddr;
        this.profile = profile;
        this.runtime = runtime;
        this.simulationService = simulationService != null ? simulationService : MeterSimulationService.standalone();
        this.profileDataService = profileDataService != null ? profileDataService : new ProfileDataService(this.simulationService);
        this.listener = listener;

        setUseLogicalNameReferencing(true);
        setMaxReceivePDUSize(profile.getMaxPduSize() > 0 ? profile.getMaxPduSize() : 1024);

        byte[] systemTitle = TransportDialectCodec.parseHex(profile.getServerSystemTitle());
        byte[] ek = TransportDialectCodec.parseHex(profile.getBlockCipherKey());
        byte[] ak = TransportDialectCodec.parseHex(profile.getAuthenticationKey());

        if (systemTitle.length == 8) {
            getCiphering().setSystemTitle(systemTitle);
        }
        if (ek.length == 16) {
            getCiphering().setBlockCipherKey(ek);
            setKek(ek);
        }
        if (ak.length == 16) {
            getCiphering().setAuthenticationKey(ak);
        }
        getCiphering().setSecuritySuite(SecuritySuite.SUITE_0);
        getCiphering().setInvocationCounter(Math.max(1L, runtime.getInvocationCounter()));
        getCiphering().setSecurity(Security.NONE);

        this.clock = new GXDLMSClock("0.0.1.0.0.255");
        syncClockFromRuntime();

        this.disconnectControl = new GXDLMSDisconnectControl("0.0.96.3.10.255");
        this.disconnectControl.setControlMode(ControlMode.MODE_4);
        syncDisconnectFromRuntime();

        this.icData0 = new GXDLMSData("0.0.43.1.0.255");
        this.icData0.setValue(new GXUInt32(Math.max(1L, runtime.getInvocationCounter())));
        this.icData1 = new GXDLMSData("0.0.43.1.1.255");
        this.icData1.setValue(new GXUInt32(Math.max(1L, runtime.getInvocationCounter())));
        this.icData2 = new GXDLMSData("0.0.43.1.2.255");
        this.icData2.setValue(new GXUInt32(Math.max(1L, runtime.getInvocationCounter())));

        GXDLMSData ldn = new GXDLMSData("0.0.42.0.0.255");
        ldn.setValue(logicalAddr.getBytes(StandardCharsets.UTF_8));

        GXDLMSData serial = new GXDLMSData("0.0.96.1.0.255");
        serial.setValue(logicalAddr.getBytes(StandardCharsets.UTF_8));

        this.securitySetup = new GXDLMSSecuritySetup("0.0.43.0.0.255");
        if (systemTitle.length == 8) {
            this.securitySetup.setServerSystemTitle(systemTitle);
        }

        // Status mapping object exposed as bit string.
        GXDLMSData statusMapping = new GXDLMSData("0.0.96.10.10.255");
        statusMapping.setObjectType(ObjectType.STATUS_MAPPING);
        statusMapping.setDataType(2, DataType.BITSTRING);
        getItems().add(statusMapping);
        getItems().add(clock);
        getItems().add(disconnectControl);
        getItems().add(icData0);
        getItems().add(icData1);
        getItems().add(icData2);
        getItems().add(ldn);
        getItems().add(serial);
        getItems().add(securitySetup);

        for (String profileObis : ProfileDataService.BUILTIN_PROFILE_OBIS) {
            getItems().add(this.profileDataService.createProfileObject(profileObis));
        }

        // Business parameter template COSEM objects (TOU / Special Days / Limiter)
        GXDLMSActivityCalendar activityCalendar = new GXDLMSActivityCalendar("0.0.13.0.0.255");
        activityCalendar.setCalendarNameActive("DEFAULT");
        activityCalendar.setCalendarNamePassive("PASSIVE");
        getItems().add(activityCalendar);
        getItems().add(new GXDLMSSpecialDaysTable("0.0.11.0.0.255"));
        GXDLMSLimiter limiter = new GXDLMSLimiter("0.0.17.0.0.255");
        limiter.setThresholdActive(new GXUInt32(10000));
        limiter.setThresholdNormal(new GXUInt32(10000));
        limiter.setThresholdEmergency(new GXUInt32(15000));
        getItems().add(limiter);

        // Class 18 Image Transfer & Prepayment COSEM objects
        GXDLMSImageTransfer imageTransfer = new GXDLMSImageTransfer("0.0.44.0.0.255");
        imageTransfer.setImageBlockSize(256);
        imageTransfer.setImageTransferEnabled(true);
        getItems().add(imageTransfer);
        getItems().add(new GXDLMSAccount("0.0.19.0.0.255"));
        getItems().add(new GXDLMSCredit("0.0.19.10.0.255"));
        getItems().add(new GXDLMSCharge("0.0.19.20.0.255"));
        this.tokenGateway = new GXDLMSTokenGateway("0.0.19.40.0.255");
        this.tokenGateway.setDeliveryMethod(TokenDelivery.REMOTE);
        this.tokenGateway.setStatusCode(TokenStatusCode.FORMAT_OK);
        this.tokenGateway.setDataValue("00000000");
        getItems().add(this.tokenGateway);

        // DCU network / NTP / AutoConnect native COSEM objects
        GXDLMSNtpSetup ntpSetup = new GXDLMSNtpSetup("0.0.25.10.0.255");
        ntpSetup.setActivated(true);
        ntpSetup.setServerAddress("pool.ntp.org");
        ntpSetup.setPort(123);
        getItems().add(ntpSetup);

        GXDLMSGprsSetup gprsSetup = new GXDLMSGprsSetup("0.0.25.4.0.255");
        gprsSetup.setAPN("internet");
        getItems().add(gprsSetup);

        GXDLMSAutoConnect autoConnect = new GXDLMSAutoConnect("0.0.2.1.0.255");
        autoConnect.setDestinations(new String[]{"127.0.0.1:4059", "127.0.0.1:4060"});
        getItems().add(autoConnect);

        initialize();
    }

    @Override
    public ProtocolFamily protocol() {
        return ProtocolFamily.DLMS_COSEM;
    }

    @Override
    public Optional<byte[]> buildEventPushFrame(EventPushPayload payload) {
        if (payload == null) {
            return Optional.empty();
        }
        byte[] frame = PushNotificationCodec.buildPushFrame(
                payload.logicalAddr() != null ? payload.logicalAddr() : logicalAddr,
                profile,
                payload.format(),
                payload.logbookObis(),
                payload.eventCode(),
                payload.alarmDesc1(),
                payload.alarmDesc2(),
                payload.alarmDesc3(),
                payload.eventDate(),
                Math.max(1L, payload.invocationCounter()));
        return frame != null && frame.length > 0 ? Optional.of(frame) : Optional.empty();
    }

    @Override
    public synchronized byte[] processFrame(byte[] request) {
        FrameReply reply = processFrameWithDelay(request);
        return reply == null ? null : reply.bytes();
    }

    @Override
    public synchronized FrameReply processFrameWithDelay(byte[] request) {
        if (request == null || request.length == 0) {
            return null;
        }
        String reqHex = TransportDialectCodec.toSpacedHex(request);
        if (runtime.isSimulateTimeout()) {
            emitLog("DOWN", "WARN", "⏱️", "已开启【模拟超时不回】，丢弃下行指令", reqHex);
            return null;
        }
        dropCurrentReply = false;
        pendingDelayMs = 0L;
        try {
            syncClockFromRuntime();
            syncDisconnectFromRuntime();
            String icFault = simulationService.getOrCreateState(logicalAddr).getIcFaultMode();
            long effectiveIc = Math.max(1L, runtime.getInvocationCounter());
            if ("JUMP_BACK".equals(icFault)) {
                effectiveIc = Math.max(1L, effectiveIc - 5L);
            }
            getCiphering().setInvocationCounter(effectiveIc);
            ensurePreEstablishedAssociationIfAllowed(request);

            byte[] reply = handleRequest(request);
            long updatedIc = getCiphering().getInvocationCounter();
            if (!"FREEZE_IC".equals(icFault) && !"JUMP_BACK".equals(icFault) && updatedIc > runtime.getInvocationCounter()) {
                runtime.setInvocationCounter(updatedIc);
            }
            if (dropCurrentReply) {
                return null;
            }
            if (reply != null && reply.length > 0) {
                if ("CORRUPT_AUTH".equals(icFault) && profile.getAuthLevel() == AuthLevel.HLS_GMAC && reply.length > 14) {
                    reply = Arrays.copyOf(reply, reply.length);
                    reply[reply.length - 1] ^= (byte) 0xFF;
                    emitLog("UP", "WARN", "🛡️", "已注入【GMAC 认证标签篡改 (CORRUPT_AUTH)】", null);
                }
                return new FrameReply(reply, pendingDelayMs);
            }
            return null;
        } catch (Exception e) {
            log.warn("DLMS handleRequest failed for {}: {}", runtime.getLogicalAddr(), e.getMessage(), e);
            emitLog("DOWN", "ERROR", "❌", "处理下行 DLMS 报文异常: " + e.getMessage(), reqHex);
            return null;
        }
    }

    @Override
    public synchronized void resetSession() {
        try {
            reset();
            getCiphering().setSecurity(Security.NONE);
        } catch (Exception e) {
            log.debug("Reset DLMS server session error: {}", e.getMessage());
        }
    }

    /**
     * When HES reuses a persistent TCP channel (e.g. after idle or without resending AARQ)
     * and sends a plaintext Get/Set/Action request on a non-HLS_GMAC meter, auto-restore
     * the DLMS association state instead of returning ExceptionResponse (D8 02 02).
     */
    private void ensurePreEstablishedAssociationIfAllowed(byte[] request) {
        if (request == null || request.length < 9) {
            return;
        }
        if (getSettings().getConnected() != ConnectionState.NONE) {
            return;
        }
        AuthLevel mode = profile.getAuthLevel();
        boolean allowPreEstablished = mode == AuthLevel.NONE
                || (profile.isPermissiveAuth() && mode != AuthLevel.HLS_GMAC);
        if (!allowPreEstablished) {
            return;
        }
        // Wrapper header: version(2)=0x0001, src/client(2), dst/server(2), len(2), APDU tag(1)
        int version = ((request[0] & 0xFF) << 8) | (request[1] & 0xFF);
        int apduTag = request[8] & 0xFF;
        if (version != 0x0001 || (apduTag != 0xC0 && apduTag != 0xC1 && apduTag != 0xC3)) {
            return;
        }
        int clientAddr = ((request[2] & 0xFF) << 8) | (request[3] & 0xFF);
        int serverAddr = ((request[4] & 0xFF) << 8) | (request[5] & 0xFF);
        if (!isTarget(serverAddr, clientAddr)) {
            return;
        }
        getSettings().setClientAddress(clientAddr);
        getSettings().setServerAddress(serverAddr);
        getSettings().getNegotiatedConformance().add(Conformance.GET);
        getSettings().getNegotiatedConformance().add(Conformance.SET);
        getSettings().getNegotiatedConformance().add(Conformance.ACTION);
        getSettings().getNegotiatedConformance().add(Conformance.BLOCK_TRANSFER_WITH_GET_OR_READ);
        getSettings().getNegotiatedConformance().add(Conformance.BLOCK_TRANSFER_WITH_SET_OR_WRITE);
        getSettings().getNegotiatedConformance().add(Conformance.SELECTIVE_ACCESS);
        getSettings().getNegotiatedConformance().add(Conformance.MULTIPLE_REFERENCES);
        getSettings().setConnected(ConnectionState.DLMS);
        emitLog("SYS", "INFO", "🔗", "已自动恢复预建立 DLMS 关联 (client=" + clientAddr + ", server=" + serverAddr + ")", null);
    }

    private void syncClockFromRuntime() {
        Instant meterInstant = VirtualClockService.currentNow().plusSeconds(runtime.getTimeOffsetSeconds());
        this.clock.setTime(new GXDateTime(Date.from(meterInstant)));
    }

    private void syncDisconnectFromRuntime() {
        boolean closed = runtime.isRelayClosed();
        this.disconnectControl.setOutputState(closed);
        ControlState cs = switch (runtime.getControlState()) {
            case 0 -> ControlState.DISCONNECTED;
            case 2 -> ControlState.READY_FOR_RECONNECTION;
            default -> ControlState.CONNECTED;
        };
        this.disconnectControl.setControlState(cs);
    }

    @Override
    protected boolean isTarget(int serverAddress, int clientAddress) {
        if (profile.isPermissiveSap()) {
            return true;
        }
        boolean serverMatch = serverAddress == profile.getServerSap();
        boolean clientMatch = clientAddress == profile.getClientSap()
                || clientAddress == profile.getPublicClientSap();
        return serverMatch && clientMatch;
    }

    @Override
    protected SourceDiagnostic onValidateAuthentication(Authentication authentication, byte[] password) {
        AuthLevel mode = profile.getAuthLevel();
        if (authentication == Authentication.NONE) {
            return mode == AuthLevel.NONE || (mode == AuthLevel.HLS_GMAC && isPublicClient())
                    ? SourceDiagnostic.NONE : SourceDiagnostic.AUTHENTICATION_FAILURE;
        }
        if (authentication == Authentication.LOW && (mode == AuthLevel.LLS || (mode == AuthLevel.HLS_GMAC && isPublicClient()))) {
            byte[] expected = profile.getLlsPassword() != null
                    ? profile.getLlsPassword().getBytes(StandardCharsets.UTF_8) : new byte[0];
            if (password != null && (Arrays.equals(expected, password)
                    || (profile.isPermissiveAuth() && password.length > 0))) {
                return SourceDiagnostic.NONE;
            }
            emitLog("DOWN", "WARN", "🔒", "LLS 密码校验失败，拒绝连接", null);
        }
        if (authentication == Authentication.HIGH_GMAC && mode == AuthLevel.HLS_GMAC && !isPublicClient()) {
            return SourceDiagnostic.NONE;
        }
        return SourceDiagnostic.AUTHENTICATION_FAILURE;
    }

    private boolean isPublicClient() {
        return getSettings().getClientAddress() == profile.getPublicClientSap();
    }

    @Override
    protected GXDLMSObject onFindObject(ObjectType objectType, int sn, String ln) {
        GXDLMSObject found = getItems().findByLN(objectType, ln);
        if (found != null) {
            return found;
        }
        if (objectType == ObjectType.DATA && "0.0.19.40.0.255".equals(ln)) {
            return legacyTokenData;
        }
        if (objectType == ObjectType.ASSOCIATION_LOGICAL_NAME && ln != null && ln.startsWith("0.0.40.0.")) {
            return getAssignedAssociation();
        }
        if (simulationService.shouldAcceptDynamicObject(logicalAddr, objectType, ln)) {
            String key = objectType.getValue() + ":" + ln;
            return dynamicObjects.computeIfAbsent(key, k -> instantiateDynamicObject(objectType, ln));
        }
        // Record unconfigured rejection when auto-mock is disabled
        if (ln != null && !ln.isBlank()) {
            simulationService.resolveRead(logicalAddr, runtime, objectType, ln, 2, false);
            emitLog("DOWN", "WARN", "❓", "收到未配置 OBIS 随抄 (" + ln + " · Class " + objectType.getValue() + ") → 返回 UndefinedObject", null);
        }
        return null;
    }

    private GXDLMSObject instantiateDynamicObject(ObjectType objectType, String ln) {
        if (objectType == ObjectType.PROFILE_GENERIC) {
            return profileDataService.createProfileObject(ln);
        }
        if (objectType != null && objectType != ObjectType.NONE && objectType.getValue() < 200) {
            try {
                GXDLMSObject created = GXDLMSClient.createObject(objectType);
                if (created != null) {
                    created.setLogicalName(ln);
                    return created;
                }
            } catch (Exception ignored) {
            }
        }
        GXDLMSData generic = new GXDLMSData(ln);
        if (objectType != null) {
            generic.setObjectType(objectType);
        }
        return generic;
    }

    private boolean isNativeComplexObject(GXDLMSObject target) {
        return target instanceof GXDLMSActivityCalendar
                || target instanceof GXDLMSSpecialDaysTable
                || target instanceof GXDLMSLimiter
                || target instanceof GXDLMSActionSchedule
                || target instanceof GXDLMSRegisterMonitor
                || target instanceof GXDLMSPushSetup
                || target instanceof GXDLMSScriptTable
                || target instanceof GXDLMSImageTransfer
                || target instanceof GXDLMSAccount
                || target instanceof GXDLMSCharge
                || target instanceof GXDLMSTokenGateway
                || target instanceof GXDLMSCredit
                || target instanceof GXDLMSNtpSetup
                || target instanceof GXDLMSGprsSetup
                || target instanceof GXDLMSAutoConnect;
    }

    @Override
    public void onPreRead(ValueEventArgs[] args) {
        for (ValueEventArgs arg : args) {
            GXDLMSObject target = arg.getTarget();
            if (target == null) {
                continue;
            }
            String ln = target.getLogicalName();
            if (ln == null) {
                continue;
            }

            // Protected security/association objects always stay functional
            if (ln.startsWith("0.0.40.0.") || "0.0.43.0.0.255".equals(ln)) {
                continue;
            }
            if (ln.startsWith("0.0.43.1.") && arg.getIndex() == 2 && target instanceof GXDLMSData data) {
                long ic = Math.max(1L, runtime.getInvocationCounter());
                data.setValue(new GXUInt32(ic));
                emitLog("DOWN", "INFO", "🔢", "收到【读帧计数器 IC (" + ln + ")】-> 返回 " + ic, null);
                continue;
            }

            if (target instanceof GXDLMSProfileGeneric pg) {
                MeterSimulationService.SimResolution access = simulationService.resolveAccessCheck(
                        logicalAddr, ObjectType.PROFILE_GENERIC, ln, arg.getIndex());
                if (access.delayMs() > 0) {
                    pendingDelayMs = Math.max(pendingDelayMs, access.delayMs());
                }
                if (access.dropFrame()) {
                    dropCurrentReply = true;
                    arg.setHandled(true);
                    emitLog("DOWN", "WARN", "⏱️", "【" + access.displayName() + " (" + ln + ")】" + access.displayValue(), null);
                    return;
                }
                if (access.errorCode() != null) {
                    arg.setError(access.errorCode());
                    arg.setHandled(true);
                    emitLog("DOWN", "WARN", "⚠️", "随抄曲线【" + access.displayName() + " (" + ln + ")】-> " + access.displayValue(), null);
                    continue;
                }
                long period = profileDataService.getCapturePeriod(logicalAddr, ln);
                pg.setCapturePeriod(period);
                profileDataService.syncProfileCaptureObjects(logicalAddr, pg);
                String pName = profileDataService.profileName(ln);
                if (arg.getIndex() == 2) {
                    if (!simulationService.isProfileReadyForRead(logicalAddr, ln)) {
                        arg.setError(ErrorCode.TEMPORARY_FAILURE);
                        arg.setHandled(true);
                        simulationService.recordRead(logicalAddr, ln, ObjectType.PROFILE_GENERIC, 2, pName,
                                "前置模板未下发 [TEMPORARY_FAILURE]", false, false);
                        emitLog("DOWN", "WARN", "🔒", "随抄/定抄曲线【" + pName + " (" + ln + ")】前置模板未下发 -> 拒绝 (TEMPORARY_FAILURE)", null);
                        continue;
                    }
                    if (arg.getRowEndIndex() == 0 && arg.getRowBeginIndex() == 0) {
                        ProfileDataService.TimeRange range = profileDataService.extractRange(arg);
                        java.util.List<Object[]> rows = profileDataService.buildRows(
                                logicalAddr, runtime, ln,
                                range != null ? range.from() : null,
                                range != null ? range.to() : null);
                        pg.clearBuffer();
                        pg.addBuffer(rows);
                        pg.setEntriesInUse(rows.size());
                        String desc = rows.size() + " 条" + (range != null ? " (按时间范围)" : arg.getSelector() == 2 ? " (按条数)" : "");
                        simulationService.recordRead(logicalAddr, ln, ObjectType.PROFILE_GENERIC, 2, pName, desc, true, false);
                        emitLog("DOWN", "INFO", "📊", "收到【随抄/定抄曲线 " + pName + " (" + ln + ")】-> 缓冲 " + desc, null);
                    }
                } else if (arg.getIndex() == 3) {
                    int cols = pg.getCaptureObjects().size();
                    simulationService.recordRead(logicalAddr, ln, ObjectType.PROFILE_GENERIC, 3, pName + " (捕获对象)", cols + " 列", true, false);
                    emitLog("DOWN", "INFO", "📐", "收到【读捕获对象 " + pName + " (" + ln + ")】-> " + cols + " 列", null);
                } else if (arg.getIndex() == 4) {
                    simulationService.recordRead(logicalAddr, ln, ObjectType.PROFILE_GENERIC, 4, pName + " (捕获周期)", period + "s", true, false);
                    emitLog("DOWN", "INFO", "⏱️", "收到【读捕获周期 " + pName + " (" + ln + ")】-> " + period + "s", null);
                } else if (arg.getIndex() == 7) {
                    int cnt = pg.getBuffer() != null && pg.getBuffer().length > 0
                            ? pg.getBuffer().length
                            : profileDataService.buildRows(logicalAddr, runtime, ln, null, null).size();
                    pg.setEntriesInUse(cnt);
                    simulationService.recordRead(logicalAddr, ln, ObjectType.PROFILE_GENERIC, 7, pName + " (已用条目)", cnt + " 条", true, false);
                }
                continue;
            }

            if (target instanceof GXDLMSImageTransfer img) {
                ImageTransferState fw = simulationService.getImageTransferState(logicalAddr);
                img.setImageBlockSize(fw.getBlockSize());
                img.setImageTransferEnabled(fw.isEnabled());
                img.setImageTransferredBlocksStatus(fw.transferStatusBitString());
                img.setImageFirstNotTransferredBlockNumber(fw.firstMissingBlock());
                gurux.dlms.objects.enums.ImageTransferStatus[] stVals = gurux.dlms.objects.enums.ImageTransferStatus.values();
                img.setImageTransferStatus(stVals[Math.max(0, Math.min(fw.getStatus(), stVals.length - 1))]);
                if (fw.getImageIdentifier() != null && !fw.getImageIdentifier().isBlank()) {
                    gurux.dlms.objects.GXDLMSImageActivateInfo info = new gurux.dlms.objects.GXDLMSImageActivateInfo();
                    info.setSize(fw.getImageSize());
                    info.setIdentification(fw.getImageIdentifier().getBytes(StandardCharsets.UTF_8));
                    info.setSignature(new byte[0]);
                    img.setImageActivateInfo(new gurux.dlms.objects.GXDLMSImageActivateInfo[]{info});
                }
                simulationService.recordRead(logicalAddr, ln, ObjectType.IMAGE_TRANSFER, arg.getIndex(),
                        "固件升级 (ImageTransfer)", "Attr#" + arg.getIndex() + " · " + fw.statusLabel(), true, false);
                continue;
            }

            if (target instanceof GXDLMSCredit credit) {
                PrepayState p = simulationService.getPrepayState(logicalAddr);
                credit.setCurrentCreditAmount((int) Math.round(p.getBalanceCurrency() * 100.0));
                credit.setWarningThreshold((int) Math.round(p.getLowBalanceThreshold() * 100.0));
                simulationService.recordRead(logicalAddr, ln, ObjectType.CREDIT, arg.getIndex(),
                        "预付费余额 (Credit)", String.format(java.util.Locale.ROOT, "%.2f", p.getBalanceCurrency()), true, false);
                continue;
            }

            if (target instanceof GXDLMSTokenGateway gw) {
                syncTokenGatewayFromState(gw);
                PrepayState p = simulationService.getPrepayState(logicalAddr);
                simulationService.recordRead(logicalAddr, ln, ObjectType.TOKEN_GATEWAY, arg.getIndex(),
                        "STS Token 网关 (Class 115)", "Attr#" + arg.getIndex() + " · " + p.getLastTokenStatusDesc(), true, false);
                continue;
            }

            if (dcuMode && "0.0.42.0.0.255".equals(ln) && arg.getIndex() == 2) {
                byte[] nameBytes = logicalAddr.getBytes(StandardCharsets.US_ASCII);
                arg.setDataType(DataType.OCTET_STRING);
                arg.setValue(nameBytes);
                arg.setHandled(true);
                emitLog("DOWN", "INFO", "📖", "收到【读 DCU 设备名】-> 返回 OCTET_STRING " + logicalAddr, null);
                continue;
            }

            if (arg.getIndex() == 2 && handleDcuStructuredRead(ln, arg)) {
                continue;
            }

            if ("0.1.96.1.130.255".equals(ln) && arg.getIndex() == 2) {
                gurux.dlms.GXArray arr = new gurux.dlms.GXArray();
                java.util.List<String> snapshot;
                synchronized (dcuWhiteList) {
                    snapshot = new java.util.ArrayList<>(dcuWhiteList);
                }
                for (String meterSn : snapshot) {
                    gurux.dlms.GXStructure row = new gurux.dlms.GXStructure();
                    row.add(logicalAddr);                                     // 0: DatacollectorId
                    row.add(meterSn);                                         // 1: MeterId (VisibleString)
                    row.add(new gurux.dlms.GXUInt8((short) 0));               // 2: ProtocolType (0 = DLMS/COSEM)
                    row.add(new gurux.dlms.GXUInt8((short) 1));               // 3: CommType (1 = RF/PLC)
                    row.add(new gurux.dlms.GXUInt8((short) 0));               // 4: Initiate control word
                    row.add(new gurux.dlms.GXUInt8((short) 1));               // 5: ClientId
                    row.add(new gurux.dlms.GXUInt8((short) 0));               // 6: SecurityControl
                    row.add(new gurux.dlms.GXUInt8((short) 1));               // 7: ContextId
                    row.add(new byte[0]);                                     // 8: SecurityKey
                    row.add(new gurux.dlms.GXUInt8((short) 1));               // 9: MechanismId
                    row.add("12345678".getBytes(StandardCharsets.US_ASCII));  // 10: MechanismKey
                    row.add(new gurux.dlms.GXUInt8((short) 0));               // 11: DedKeyEnable
                    row.add(new byte[0]);                                     // 12: PSK
                    arr.add(row);
                }
                arg.setDataType(DataType.ARRAY);
                arg.setValue(arr);
                arg.setHandled(true);
                emitLog("DOWN", "INFO", "📋", "收到【读 DCU 白名单】-> 返回 " + snapshot.size() + " 块表", null);
                continue;
            }

            if (isNativeComplexObject(target)) {
                MeterSimulationService.SimResolution access = simulationService.resolveAccessCheck(
                        logicalAddr, target.getObjectType(), ln, arg.getIndex());
                if (access.delayMs() > 0) pendingDelayMs = Math.max(pendingDelayMs, access.delayMs());
                if (access.dropFrame()) {
                    dropCurrentReply = true;
                    arg.setHandled(true);
                    return;
                }
                if (access.errorCode() != null) {
                    arg.setError(access.errorCode());
                    arg.setHandled(true);
                    continue;
                }
                simulationService.recordRead(logicalAddr, ln, target.getObjectType(), arg.getIndex(),
                        target.getObjectType().name(), "Attr#" + arg.getIndex() + " [原生对象]", true, false);
                continue;
            }

            boolean isBuiltInCore = "0.0.1.0.0.255".equals(ln)
                    || "0.0.96.3.10.255".equals(ln)
                    || target.getObjectType() == ObjectType.STATUS_MAPPING;

            MeterSimulationService.SimResolution res = simulationService.resolveRead(
                    logicalAddr, runtime, target.getObjectType(), ln, arg.getIndex(), isBuiltInCore);
            if (res.delayMs() > 0) {
                pendingDelayMs = Math.max(pendingDelayMs, res.delayMs());
            }
            if (res.dropFrame()) {
                dropCurrentReply = true;
                arg.setHandled(true);
                emitLog("DOWN", "WARN", "⏱️", "【" + res.displayName() + " (" + ln + ")】" + res.displayValue(), null);
                return;
            }
            if (res.errorCode() != null) {
                arg.setError(res.errorCode());
                arg.setHandled(true);
                emitLog("DOWN", "WARN", "⚠️", "随抄【" + res.displayName() + " (" + ln + ")】-> " + res.displayValue(), null);
                continue;
            }
            if (res.handled()) {
                if (target instanceof GXDLMSRegister reg) {
                    reg.setScaler(Math.pow(10, res.scaler()));
                    reg.setUnit(res.unit());
                    if (arg.getIndex() == 3) {
                        emitLog("DOWN", "INFO", "📐", "随抄【" + res.displayName() + " (" + ln + ")】量纲/单位 -> " + res.displayValue(), null);
                        continue;
                    }
                }
                if (target instanceof GXDLMSExtendedRegister extReg && arg.getIndex() == 5 && res.captureTime() != null) {
                    extReg.setCaptureTime(new GXDateTime(res.captureTime()));
                    emitLog("DOWN", "INFO", "🕒", "随抄【" + res.displayName() + " (" + ln + ")】发生时间 -> " + res.displayValue(), null);
                    continue;
                }
                arg.setDataType(res.gxDataType());
                arg.setValue(res.typedValue());
                arg.setHandled(true);
                emitLog("DOWN", "INFO", "📖", "随抄【" + res.displayName() + " (" + ln + ")】-> 返回 "
                        + res.displayValue() + (res.autoMocked() ? " [字典全通]" : ""), null);
                continue;
            }

            // Built-in core objects (Clock, StatusMapping, DisconnectControl)
            if ("0.0.1.0.0.255".equals(ln) && arg.getIndex() == 2) {
                syncClockFromRuntime();
                Instant meterNow = VirtualClockService.currentNow().plusSeconds(runtime.getTimeOffsetSeconds());
                emitLog("DOWN", "INFO", "🕒", "收到【抄读时钟】-> 返回 " + LOG_TIME_FMT.format(meterNow)
                        + (runtime.getTimeOffsetSeconds() != 0 ? " (偏移 " + runtime.getTimeOffsetSeconds() + "s)" : ""), null);
            } else if (target.getObjectType() == ObjectType.STATUS_MAPPING && arg.getIndex() == 2) {
                String state = runtime.isRelayClosed() ? "1" : "0";
                arg.setValue(new GXBitString(state));
                arg.setHandled(true);
                emitLog("DOWN", "INFO", "🔌", "收到【读状态字】-> 继电器状态: " + state, null);
            } else if ("0.0.96.3.10.255".equals(ln)) {
                syncDisconnectFromRuntime();
                if (arg.getIndex() == 2 || arg.getIndex() == 3) {
                    emitLog("DOWN", "INFO", "🔌", "收到【读继电器状态】-> 当前状态: "
                            + (runtime.isRelayClosed() ? "合闸" : "拉闸"), null);
                }
            }
        }
    }

    @Override
    public void onPostRead(ValueEventArgs[] args) { }

    @Override
    public void onPreGet(ValueEventArgs[] args) { }

    @Override
    public void onPostGet(ValueEventArgs[] args) { }

    @Override
    protected void onPreWrite(ValueEventArgs[] args) {
        for (ValueEventArgs arg : args) {
            GXDLMSObject target = arg.getTarget();
            if (target == null || target.getLogicalName() == null) {
                continue;
            }
            String ln = target.getLogicalName();
            if (ln.startsWith("0.0.40.0.") || ln.startsWith("0.0.43.")) {
                continue;
            }
            MeterSimulationService.SimResolution access = simulationService.resolveAccessCheck(
                    logicalAddr, target.getObjectType(), ln, arg.getIndex());
            if (access.delayMs() > 0) {
                pendingDelayMs = Math.max(pendingDelayMs, access.delayMs());
            }
            if (access.dropFrame()) {
                dropCurrentReply = true;
                arg.setHandled(true);
                emitLog("DOWN", "WARN", "⏱️", "SET【" + access.displayName() + " (" + ln + ")】超时丢弃", null);
                CommandLedgerService.recordStatic(logicalAddr, "SET", ln, "Attr#" + arg.getIndex(),
                        "写入 " + access.displayName(), "Write " + access.displayName(),
                        String.valueOf(arg.getValue()), "TIMEOUT", "-", "已注入超时丢弃");
                return;
            }
            if (access.errorCode() != null) {
                arg.setError(access.errorCode());
                arg.setHandled(true);
                emitLog("DOWN", "WARN", "⚠️", "SET【" + access.displayName() + " (" + ln + ")】-> " + access.displayValue(), null);
                CommandLedgerService.recordStatic(logicalAddr, "SET", ln, "Attr#" + arg.getIndex(),
                        "写入 " + access.displayName(), "Write " + access.displayName(),
                        String.valueOf(arg.getValue()), "FAILED", "-", access.errorCode().name());
                return;
            }
            if ("0.0.1.0.0.255".equals(ln) && arg.getIndex() == 2) {
                clockOldEpochSecForWrite = VirtualClockService.currentNow().getEpochSecond() + runtime.getTimeOffsetSeconds();
                continue;
            }
            if (target instanceof GXDLMSProfileGeneric pg) {
                if (arg.getIndex() == 4) {
                    long oldPeriod = profileDataService.getCapturePeriod(logicalAddr, ln);
                    long period = arg.getValue() instanceof Number n ? n.longValue() : oldPeriod;
                    simulationService.setProfileCapturePeriod(logicalAddr, ln, period);
                    pg.setCapturePeriod(period);
                    arg.setHandled(true);
                    emitLog("DOWN", "SUCCESS", "✍️", "收到【下发捕获周期 SET】" + ln + " -> " + period + "s", null);
                    CommandLedgerService.recordStatic(logicalAddr, "SET", ln, "Attr#4",
                            "设置曲线捕获周期", "Set Capture Period", period + "s", "SUCCESS", oldPeriod + "s", period + "s");
                    listener.onStateChanged();
                    continue;
                }
                if (arg.getIndex() == 3) {
                    java.util.List<CaptureObjectDef> parsed = parseCaptureObjectsValue(arg.getValue());
                    simulationService.setProfileCaptureObjects(logicalAddr, ln, parsed);
                    profileDataService.syncProfileCaptureObjects(logicalAddr, pg);
                    String desc = "捕获对象 " + parsed.size() + " 列";
                    simulationService.recordWrite(logicalAddr, ObjectType.PROFILE_GENERIC, ln, 3, desc);
                    arg.setHandled(true);
                    emitLog("DOWN", "SUCCESS", "✍️", "收到【下发捕获对象 SET】" + ln + " -> " + desc, null);
                    CommandLedgerService.recordStatic(logicalAddr, "SET", ln, "Attr#3",
                            "配置曲线捕获对象", "Set Capture Objects", parsed.size() + " cols", "SUCCESS", "-", desc);
                    listener.onStateChanged();
                    continue;
                }
            }
            if ("0.0.19.40.0.255".equals(ln) && arg.getIndex() == 2) {
                String tokenStr = extractTokenString(arg.getValue());
                MeterSimulationService.StsTokenApplyResult res = simulationService.applyStsTokenDetailed(
                        logicalAddr, tokenStr, null, "REMOTE", runtime);
                syncTokenGatewayFromState(this.tokenGateway);
                arg.setHandled(true);
                if (res.accepted()) {
                    simulationService.recordWrite(logicalAddr, target.getObjectType(), ln, 2, tokenStr + " -> " + res.message());
                    emitLog("DOWN", "SUCCESS", "💳", "收到【STS Token 下发 SET】-> " + res.message(), null);
                    CommandLedgerService.recordStatic(logicalAddr, "SET", ln, "Attr#2",
                            "下发 STS 预付费 Token", "Apply STS Token", tokenStr, "SUCCESS", "-", res.message());
                } else {
                    arg.setError(ErrorCode.OTHER_REASON);
                    emitLog("DOWN", "WARN", "💳", "收到【STS Token 下发 SET】验签拒绝 -> " + res.message(), null);
                    CommandLedgerService.recordStatic(logicalAddr, "SET", ln, "Attr#2",
                            "下发 STS 预付费 Token", "Apply STS Token", tokenStr, "FAILED", "-", res.message());
                }
                listener.onStateChanged();
                continue;
            }
            if (("0.1.96.1.130.255".equals(ln) || "0.1.96.1.137.255".equals(ln) || "0.1.96.1.138.255".equals(ln))
                    && arg.getIndex() == 2) {
                int added = 0;
                int removed = 0;
                Object raw = arg.getValue();
                java.util.List<?> entries = raw instanceof java.util.List<?> l ? l
                        : (raw instanceof Object[] oa ? java.util.Arrays.asList(oa) : java.util.List.of());
                for (Object entry : entries) {
                    java.util.List<?> fields = entry instanceof java.util.List<?> fl ? fl
                            : (entry instanceof Object[] fa ? java.util.Arrays.asList(fa) : java.util.List.of());
                    if (fields.size() >= 13) {
                        String sn = extractAsciiString(fields.get(1));
                        if (!sn.isBlank()) {
                            dcuWhiteList.add(sn);
                            added++;
                        }
                    } else if (fields.size() == 2) {
                        String sn = extractAsciiString(fields.get(0));
                        if (!sn.isBlank() && dcuWhiteList.remove(sn)) {
                            removed++;
                        }
                    }
                }
                arg.setHandled(true);
                emitLog("DOWN", "SUCCESS", "📋", "收到【更新 DCU 白名单 SET】(" + ln + ") 新增 " + added
                        + " / 删除 " + removed + " -> 当前 " + dcuWhiteList.size() + " 块表", null);
                listener.onStateChanged();
                continue;
            }
            if (isNativeComplexObject(target)) {
                // Let Gurux decode and store the native COSEM structure; status recorded in onPostWrite
                continue;
            }
            simulationService.recordWrite(logicalAddr, target.getObjectType(), ln, arg.getIndex(), arg.getValue());
            classifyAndMarkTemplate(target, ln, arg.getIndex(), arg.getValue());
            arg.setHandled(true);
            emitLog("DOWN", "SUCCESS", "✍️", "收到【下发参数 SET】" + ln + " Attr#" + arg.getIndex(), null);
            CommandLedgerService.recordStatic(logicalAddr, "SET", ln, "Attr#" + arg.getIndex(),
                    "下发参数设置", "Write Parameter", String.valueOf(arg.getValue()), "SUCCESS", "-", "OK");
            listener.onStateChanged();
        }
    }

    @Override
    protected void onPostWrite(ValueEventArgs[] args) {
        for (ValueEventArgs arg : args) {
            GXDLMSObject target = arg.getTarget();
            if (arg.getError() != ErrorCode.OK || target == null || target.getLogicalName() == null) {
                continue;
            }
            String ln = target.getLogicalName();
            if ("0.0.1.0.0.255".equals(ln) && arg.getIndex() == 2) {
                GXDateTime written = clock.getTime();
                if (written != null && written.getMeterCalendar() != null) {
                    long writtenSec = written.getMeterCalendar().getTimeInMillis() / 1000L;
                    long nowSec = VirtualClockService.currentNow().getEpochSecond();
                    long newOffset = writtenSec - nowSec;
                    runtime.setTimeOffsetSeconds(newOffset);
                    simulationService.appendEvent(logicalAddr, ProfileDataService.OBIS_LOG_STD, 4,
                            "对时变更 (旧时钟)", "AUTO_CLOCK", 0L, false, null,
                            Instant.ofEpochSecond(clockOldEpochSecForWrite > 0 ? clockOldEpochSecForWrite : nowSec));
                    simulationService.appendEvent(logicalAddr, ProfileDataService.OBIS_LOG_STD, 5,
                            "对时变更 (新时钟)", "AUTO_CLOCK", 0L, false, null,
                            Instant.ofEpochSecond(writtenSec));
                    String oldClockStr = LOG_TIME_FMT.format(Instant.ofEpochSecond(clockOldEpochSecForWrite > 0 ? clockOldEpochSecForWrite : nowSec));
                    String newClockStr = LOG_TIME_FMT.format(Instant.ofEpochSecond(writtenSec));
                    emitLog("DOWN", "SUCCESS", "🕒", "收到【对时设置】-> 已校时为 "
                            + newClockStr + " (偏移 " + newOffset + "s)", null);
                    CommandLedgerService.recordStatic(logicalAddr, "SET", ln, "Attr#2",
                            "远程对时校表", "Set Meter Clock", newClockStr, "SUCCESS", oldClockStr, newClockStr);
                    listener.onStateChanged();
                }
            } else if (isNativeComplexObject(target)) {
                simulationService.recordWrite(logicalAddr, target.getObjectType(), ln, arg.getIndex(), arg.getValue());
                classifyAndMarkTemplate(target, ln, arg.getIndex(), arg.getValue());
                if (target instanceof GXDLMSLimiter lim && arg.getIndex() == 4 && lim.getThresholdNormal() instanceof Number n) {
                    double val = n.doubleValue();
                    double kw = val > 200.0 ? val / 1000.0 : val;
                    simulationService.configurePrepayAndLimiter(logicalAddr, null, null, null, null, null, null, kw);
                }
                emitLog("DOWN", "SUCCESS", "✍️", "收到【下发业务模板 SET】" + ln + " (" + target.getObjectType() + ") Attr#" + arg.getIndex(), null);
                listener.onStateChanged();
            }
        }
    }

    @Override
    protected void onPreAction(ValueEventArgs[] args) {
        for (ValueEventArgs arg : args) {
            GXDLMSObject target = arg.getTarget();
            if (target == null) {
                continue;
            }
            if ("0.0.96.3.10.255".equals(target.getLogicalName()) && (arg.getIndex() == 1 || arg.getIndex() == 2)) {
                if (runtime.isSimulateRelayFail()) {
                    arg.setError(ErrorCode.HARDWARE_FAULT);
                    arg.setHandled(true);
                    simulationService.appendEvent(logicalAddr, ProfileDataService.OBIS_LOG_RELAY, 68,
                            "远程拉合闸失败", "AUTO_RELAY", 0L, false, null, VirtualClockService.currentNow());
                    emitLog("DOWN", "WARN", "⚠️", "收到【远程" + (arg.getIndex() == 1 ? "拉闸" : "合闸")
                            + "】-> 已开启故障模拟，返回 HARDWARE_FAULT", null);
                    CommandLedgerService.recordStatic(logicalAddr, "ACTION", "0.0.96.3.10.255", "Method#" + arg.getIndex(),
                            arg.getIndex() == 1 ? "远程拉闸断电" : "远程合闸复电",
                            arg.getIndex() == 1 ? "Remote Disconnect" : "Remote Reconnect",
                            "relay", "FAILED", runtime.isRelayClosed() ? "合闸" : "拉闸", "HARDWARE_FAULT");
                    listener.onStateChanged();
                    return;
                }
                if (arg.getIndex() == 1) {
                    String before = runtime.isRelayClosed() ? "合闸" : "拉闸";
                    disconnectControl.setOutputState(false);
                    disconnectControl.setControlState(ControlState.DISCONNECTED);
                    simulationService.syncRelayTransition(logicalAddr, runtime, false);
                    arg.setHandled(true);
                    simulationService.appendEvent(logicalAddr, ProfileDataService.OBIS_LOG_RELAY, 62,
                            "远程拉闸 (Remote disconnection)", "AUTO_RELAY", 0L, false, null, VirtualClockService.currentNow());
                    emitLog("DOWN", "SUCCESS", "🔌", "收到【远程拉闸】-> 继电器已断开，返回成功", null);
                    CommandLedgerService.recordStatic(logicalAddr, "ACTION", "0.0.96.3.10.255", "Method#1",
                            "远程拉闸断电", "Remote Disconnect", "disconnect()", "SUCCESS", before, "拉闸");
                    listener.onStateChanged();
                } else {
                    String before = runtime.isRelayClosed() ? "合闸" : "拉闸";
                    disconnectControl.setOutputState(true);
                    disconnectControl.setControlState(ControlState.CONNECTED);
                    simulationService.syncRelayTransition(logicalAddr, runtime, true);
                    arg.setHandled(true);
                    simulationService.appendEvent(logicalAddr, ProfileDataService.OBIS_LOG_RELAY, 63,
                            "远程合闸 (Remote connection)", "AUTO_RELAY", 0L, false, null, VirtualClockService.currentNow());
                    emitLog("DOWN", "SUCCESS", "⚡", "收到【远程合闸】-> 继电器已闭合，返回成功", null);
                    CommandLedgerService.recordStatic(logicalAddr, "ACTION", "0.0.96.3.10.255", "Method#2",
                            "远程合闸复电", "Remote Reconnect", "reconnect()", "SUCCESS", before, "合闸");
                    listener.onStateChanged();
                }
            } else if ("0.0.128.54.0.255".equals(target.getLogicalName()) && arg.getIndex() == 2) {
                gurux.dlms.GXStructure lpStruct = new gurux.dlms.GXStructure();
                long tpId = arg.getParameters() instanceof Number n ? n.longValue() : 0L;
                lpStruct.add(new GXUInt32(tpId));
                lpStruct.add(new gurux.dlms.GXArray()); // daily
                lpStruct.add(new gurux.dlms.GXArray()); // monthly
                lpStruct.add(new gurux.dlms.GXArray()); // minute
                gurux.dlms.GXByteBuffer bb = new gurux.dlms.GXByteBuffer();
                GXCommon.setData(getSettings(), bb, DataType.STRUCTURE, lpStruct);
                arg.setByteArray(true);
                arg.setValue(bb.array());
                arg.setHandled(true);
                emitLog("DOWN", "SUCCESS", "📊", "收到【DCU 负荷曲线 Action】0.0.128.54.0.255 Method#2 (tpId=" + tpId + ") -> 返回 4 字段结构", null);
            } else if (target instanceof GXDLMSActivityCalendar cal && arg.getIndex() == 1) {
                if (cal.getCalendarNamePassive() != null && !cal.getCalendarNamePassive().isEmpty()) {
                    cal.setCalendarNameActive(cal.getCalendarNamePassive());
                }
                if (cal.getSeasonProfilePassive() != null) {
                    cal.setSeasonProfileActive(cal.getSeasonProfilePassive());
                }
                if (cal.getWeekProfileTablePassive() != null) {
                    cal.setWeekProfileTableActive(cal.getWeekProfileTablePassive());
                }
                if (cal.getDayProfileTablePassive() != null) {
                    cal.setDayProfileTableActive(cal.getDayProfileTablePassive());
                }
                arg.setHandled(true);
                simulationService.markTemplateConfigured(logicalAddr, "tou_config", "TOU 分时费率",
                        cal.getLogicalName(), "已激活 (Method 1)");
                simulationService.appendEvent(logicalAddr, ProfileDataService.OBIS_LOG_STD, 9,
                        "TOU 费率表激活", "AUTO_TOU", 0L, false, null, VirtualClockService.currentNow());
                emitLog("DOWN", "SUCCESS", "📅", "收到【激活 TOU 分时费率表 ACTION】-> 切换为 " + cal.getCalendarNameActive(), null);
                CommandLedgerService.recordStatic(logicalAddr, "ACTION", cal.getLogicalName(), "Method#1",
                        "激活 TOU 费率表", "Activate TOU Calendar", String.valueOf(cal.getCalendarNameActive()),
                        "SUCCESS", "Passive", String.valueOf(cal.getCalendarNameActive()));
                listener.onStateChanged();
            } else if (target instanceof GXDLMSProfileGeneric pg && (arg.getIndex() == 1 || arg.getIndex() == 2)) {
                arg.setHandled(true);
                emitLog("DOWN", "SUCCESS", "📊", "收到【曲线 " + (arg.getIndex() == 1 ? "复位 Reset" : "立即捕获 Capture")
                        + " ACTION】" + pg.getLogicalName(), null);
                listener.onStateChanged();
            } else if (target instanceof GXDLMSImageTransfer) {
                handleImageTransferAction(arg);
            } else if (target instanceof GXDLMSSecuritySetup && arg.getIndex() == 2) {
                handleGlobalKeyTransferAction(arg);
            } else if ((target instanceof GXDLMSTokenGateway || "0.0.19.40.0.255".equals(target.getLogicalName())) && arg.getIndex() == 1) {
                handleTokenGatewayEnterAction(arg);
            }
        }
    }

    private void handleTokenGatewayEnterAction(ValueEventArgs arg) {
        String tokenStr = extractTokenString(arg.getParameters());
        MeterSimulationService.StsTokenApplyResult res = simulationService.applyStsTokenDetailed(
                logicalAddr, tokenStr, null, "REMOTE", runtime);
        syncTokenGatewayFromState(this.tokenGateway);

        gurux.dlms.GXStructure statusStruct = new gurux.dlms.GXStructure();
        statusStruct.add(new GXEnum(res.cosemStatusCode()));
        statusStruct.add(new GXBitString("00000000"));
        gurux.dlms.GXByteBuffer bb = new gurux.dlms.GXByteBuffer();
        GXCommon.setData(getSettings(), bb, DataType.STRUCTURE, statusStruct);
        arg.setByteArray(true);
        arg.setValue(bb.array());
        arg.setHandled(true);

        if (res.accepted()) {
            emitLog("DOWN", "SUCCESS", "💳", "收到【STS Token 远程投递 ACTION enter】-> " + res.message(), null);
            CommandLedgerService.recordStatic(logicalAddr, "ACTION", "0.0.19.40.0.255", "Method#1",
                    "远程投递 STS Token", "TokenGateway.enter()", tokenStr, "SUCCESS", "-", res.message());
        } else {
            emitLog("DOWN", "WARN", "💳", "收到【STS Token 远程投递 ACTION enter】验签拒绝 -> " + res.message(), null);
            CommandLedgerService.recordStatic(logicalAddr, "ACTION", "0.0.19.40.0.255", "Method#1",
                    "远程投递 STS Token", "TokenGateway.enter()", tokenStr, "FAILED", "-", res.message());
        }
        listener.onStateChanged();
    }

    private void syncTokenGatewayFromState(GXDLMSTokenGateway gw) {
        if (gw == null) return;
        PrepayState p = simulationService.getPrepayState(logicalAddr);
        String tok = p.getLastToken() != null ? p.getLastToken() : "";
        gw.setToken(tok.getBytes(StandardCharsets.US_ASCII));
        long tsMs = p.getLastTokenTimeEpochMs() > 0
                ? p.getLastTokenTimeEpochMs()
                : VirtualClockService.currentNow().toEpochMilli();
        gw.setTime(new GXDateTime(new Date(tsMs)));
        gw.setDeliveryMethod(TokenDelivery.REMOTE);
        TokenStatusCode code = TokenStatusCode.forValue(p.getLastTokenStatusCode());
        gw.setStatusCode(code != null ? code : TokenStatusCode.FORMAT_OK);
        gw.setDataValue("00000000");
        gw.setDescriptions(java.util.List.of(p.getLastTokenStatusDesc() != null ? p.getLastTokenStatusDesc() : "IDLE"));
    }

    private String extractTokenString(Object raw) {
        if (raw == null) return "";
        if (raw instanceof byte[] b) return new String(b, StandardCharsets.UTF_8).trim();
        if (raw instanceof gurux.dlms.GXByteBuffer bb) return new String(bb.array(), StandardCharsets.UTF_8).trim();
        if (raw instanceof java.util.List<?> list && !list.isEmpty()) return extractTokenString(list.get(0));
        if (raw instanceof Object[] arr && arr.length > 0) return extractTokenString(arr[0]);
        return String.valueOf(raw).trim();
    }

    private void handleImageTransferAction(ValueEventArgs arg) {
        int m = arg.getIndex();
        if (m == 1) {
            java.util.List<?> params = toList(arg.getParameters());
            String imageId = "FW-NEW";
            long imageSize = 1024L;
            if (params != null && !params.isEmpty()) {
                Object idObj = params.get(0);
                if (idObj instanceof byte[] b) imageId = new String(b, StandardCharsets.UTF_8).trim();
                else if (idObj != null) imageId = String.valueOf(idObj);
                if (params.size() > 1 && params.get(1) instanceof Number n) imageSize = n.longValue();
            }
            simulationService.initiateImageTransfer(logicalAddr, imageId, imageSize);
            arg.setHandled(true);
            emitLog("DOWN", "SUCCESS", "📦", "收到【固件升级初始化 Method#1】镜像=" + imageId + " 大小=" + imageSize + "B", null);
            CommandLedgerService.recordStatic(logicalAddr, "ACTION", "0.0.44.0.0.255", "Method#1",
                    "OTA 升级初始化", "OTA Initiate", imageId + " (" + imageSize + "B)", "SUCCESS", "Idle", "Initiated");
            listener.onStateChanged();
        } else if (m == 2) {
            java.util.List<?> params = toList(arg.getParameters());
            int blockNo = (params != null && !params.isEmpty() && params.get(0) instanceof Number n) ? n.intValue() : 0;
            boolean accepted = simulationService.receiveImageBlock(logicalAddr, blockNo);
            arg.setHandled(true);
            if (!accepted) {
                emitLog("DOWN", "WARN", "📦", "收到【固件分块传输 Method#2】Block#" + blockNo + " -> 模拟丢块 (等待 HES 补传)", null);
            } else {
                ImageTransferState fw = simulationService.getImageTransferState(logicalAddr);
                if (blockNo == 0 || blockNo % 5 == 0 || blockNo == fw.getTotalBlocks() - 1) {
                    emitLog("DOWN", "INFO", "📦", "收到【固件分块传输 Method#2】Block#" + blockNo
                            + " (已收 " + fw.getReceivedBlocks().size() + "/" + fw.getTotalBlocks() + ")", null);
                }
            }
            listener.onStateChanged();
        } else if (m == 3) {
            boolean ok = simulationService.verifyImageTransfer(logicalAddr);
            arg.setHandled(true);
            if (!ok) {
                arg.setError(ErrorCode.OTHER_REASON);
                emitLog("DOWN", "WARN", "📦", "收到【固件校验 Method#3】-> 校验失败 (存在缺块或开启了失败模拟)", null);
            } else {
                emitLog("DOWN", "SUCCESS", "📦", "收到【固件校验 Method#3】-> 校验通过 (VERIFICATION_SUCCESSFUL)", null);
            }
            listener.onStateChanged();
        } else if (m == 4) {
            boolean ok = simulationService.activateImageTransfer(logicalAddr);
            arg.setHandled(true);
            if (!ok) {
                arg.setError(ErrorCode.HARDWARE_FAULT);
                emitLog("DOWN", "WARN", "📦", "收到【固件激活 Method#4】-> 激活失败 (HARDWARE_FAULT)", null);
                CommandLedgerService.recordStatic(logicalAddr, "ACTION", "0.0.44.0.0.255", "Method#4",
                        "OTA 固件激活", "OTA Activate", "-", "FAILED", "-", "HARDWARE_FAULT");
            } else {
                ImageTransferState fw = simulationService.getImageTransferState(logicalAddr);
                emitLog("DOWN", "SUCCESS", "🚀", "收到【固件激活 Method#4】-> 激活成功，当前版本已切换为 " + fw.getActiveFirmwareVersion(), null);
                CommandLedgerService.recordStatic(logicalAddr, "ACTION", "0.0.44.0.0.255", "Method#4",
                        "OTA 固件激活", "OTA Activate", fw.getActiveFirmwareVersion(), "SUCCESS", "-", fw.getActiveFirmwareVersion());
            }
            listener.onStateChanged();
        }
    }

    private void handleGlobalKeyTransferAction(ValueEventArgs arg) {
        java.util.List<?> entries = toList(arg.getParameters());
        int updated = 0;
        byte[] kek = TransportDialectCodec.parseHex(profile.getBlockCipherKey());
        if (entries != null) {
            for (Object entry : entries) {
                java.util.List<?> pair = toList(entry);
                if (pair == null || pair.size() < 2) continue;
                int keyType = pair.get(0) instanceof Number n ? n.intValue() : -1;
                byte[] rawKey = null;
                if (pair.get(1) instanceof byte[] b) rawKey = b;
                else if (pair.get(1) instanceof gurux.dlms.GXByteBuffer bb) rawKey = bb.array();
                if (rawKey == null || rawKey.length < 16) continue;
                byte[] plainKey = rawKey;
                if (rawKey.length == 24 && kek != null && kek.length == 16) {
                    try {
                        plainKey = gurux.dlms.secure.GXDLMSSecureClient.decrypt(kek, rawKey);
                    } catch (Exception ignored) {
                        plainKey = Arrays.copyOfRange(rawKey, rawKey.length - 16, rawKey.length);
                    }
                }
                String hex = TransportDialectCodec.toSpacedHex(plainKey).replace(" ", "");
                if (keyType == 0) {
                    profile.setBlockCipherKey(hex);
                    getCiphering().setBlockCipherKey(plainKey);
                    updated++;
                } else if (keyType == 2) {
                    profile.setAuthenticationKey(hex);
                    getCiphering().setAuthenticationKey(plainKey);
                    updated++;
                }
            }
        }
        arg.setHandled(true);
        simulationService.appendEvent(logicalAddr, ProfileDataService.OBIS_LOG_STD, 12,
                "密钥在线轮换成功 (更新 " + updated + " 组密钥)", "AUTO_SECURITY", 0L, false, null, Instant.now());
        emitLog("DOWN", "SUCCESS", "🔑", "收到【密钥在线轮换 global_key_transfer】-> 已热更新 " + updated + " 组密钥", null);
        listener.onStateChanged();
    }

    @Override
    protected void onPostAction(ValueEventArgs[] args) {
        for (ValueEventArgs arg : args) {
            GXDLMSObject target = arg.getTarget();
            if (arg.getError() == ErrorCode.OK && target instanceof GXDLMSSpecialDaysTable sdt) {
                simulationService.markTemplateConfigured(logicalAddr, "tou_config", "TOU 分时费率",
                        sdt.getLogicalName(), "节假日表已更新 (M" + arg.getIndex() + ")");
                emitLog("DOWN", "SUCCESS", "📅", "收到【节假日表 ACTION】" + sdt.getLogicalName() + " Method#" + arg.getIndex(), null);
                listener.onStateChanged();
            }
        }
    }

    private java.util.List<CaptureObjectDef> parseCaptureObjectsValue(Object rawVal) {
        java.util.List<CaptureObjectDef> result = new java.util.ArrayList<>();
        java.util.List<?> outer = toList(rawVal);
        if (outer == null) return result;
        for (Object item : outer) {
            java.util.List<?> fields = toList(item);
            if (fields == null || fields.size() < 2) continue;
            int classId = fields.get(0) instanceof Number n ? n.intValue() : 1;
            String obis = null;
            Object lnObj = fields.get(1);
            if (lnObj instanceof byte[] bytes) {
                obis = GXCommon.toLogicalName(bytes);
            } else if (lnObj != null) {
                obis = GXCommon.toLogicalName(lnObj);
            }
            if (obis == null || obis.isBlank()) continue;
            int attrIdx = fields.size() > 2 && fields.get(2) instanceof Number n ? n.intValue() : 2;
            int dataIdx = fields.size() > 3 && fields.get(3) instanceof Number n ? n.intValue() : 0;
            result.add(new CaptureObjectDef(classId, obis, attrIdx, dataIdx));
        }
        return result;
    }

    private java.util.List<?> toList(Object obj) {
        if (obj instanceof java.util.List<?> l) return l;
        if (obj instanceof Object[] arr) return Arrays.asList(arr);
        return null;
    }

    private void classifyAndMarkTemplate(GXDLMSObject target, String ln, int attrIndex, Object rawValue) {
        if (target instanceof GXDLMSActivityCalendar || "0.0.13.0.0.255".equals(ln)) {
            simulationService.markTemplateConfigured(logicalAddr, "tou_config", "TOU 分时费率", ln, "Attr#" + attrIndex + " 已下发");
        } else if (target instanceof GXDLMSSpecialDaysTable || "0.0.11.0.0.255".equals(ln)) {
            simulationService.markTemplateConfigured(logicalAddr, "tou_config", "TOU 分时费率", ln, "节假日已下发");
        } else if (target instanceof GXDLMSLimiter || "0.0.17.0.0.255".equals(ln)) {
            String detail = rawValue instanceof Number n ? ("阈值 " + n.longValue()) : ("Attr#" + attrIndex + " 已下发");
            simulationService.markTemplateConfigured(logicalAddr, "limiter_config", "负荷限流 (Limiter)", ln, detail);
        } else if (ln != null && (ln.startsWith("0.0.97.98.1") || ln.startsWith("0.0.97.98.2"))) {
            simulationService.markTemplateConfigured(logicalAddr, "alarm_filter", "告警过滤器", ln, "已下发");
        } else if (ln != null && (ln.startsWith("0.0.21.0."))) {
            simulationService.markTemplateConfigured(logicalAddr, "display_config", "轮显配置 (Display)", ln, "已下发");
        }
    }

    @Override
    protected void onConnected(GXDLMSConnectionEventArgs connectionInfo) {
        emitLog("SYS", "SUCCESS", "🔗", "DLMS 应用关联 (AA) 建立成功", null);
    }

    @Override
    protected void onInvalidConnection(GXDLMSConnectionEventArgs connectionInfo) {
        emitLog("SYS", "WARN", "🚫", "收到无效的 DLMS 应用关联请求", null);
    }

    @Override
    protected void onDisconnected(GXDLMSConnectionEventArgs connectionInfo) {
        emitLog("SYS", "INFO", "🔓", "DLMS 应用关联 (AA) 已释放", null);
    }

    @Override
    protected AccessMode onGetAttributeAccess(ValueEventArgs arg) {
        String ln = arg.getTarget().getLogicalName();
        if (profile.getAuthLevel() == AuthLevel.HLS_GMAC && isPublicClient()) {
            return ln.startsWith("0.0.43.1.") && arg.getIndex() == 2 ? AccessMode.READ : AccessMode.NO_ACCESS;
        }
        if (ln == null || ln.startsWith("0.0.40.0.") || ln.startsWith("0.0.43.") || arg.getIndex() <= 1) {
            return AccessMode.READ;
        }
        if (arg.getTarget() instanceof GXDLMSProfileGeneric) {
            return (arg.getIndex() == 3 || arg.getIndex() == 4) ? AccessMode.READ_WRITE : AccessMode.READ;
        }
        if ("0.0.96.3.10.255".equals(ln)) {
            return AccessMode.READ;
        }
        return AccessMode.READ_WRITE;
    }

    @Override
    protected MethodAccessMode onGetMethodAccess(ValueEventArgs arg) {
        if (profile.getAuthLevel() == AuthLevel.HLS_GMAC && isPublicClient()) return MethodAccessMode.NO_ACCESS;
        var target = arg.getTarget();
        boolean allowed = (target instanceof GXDLMSAssociationLogicalName && arg.getIndex() == 1)
                || (target instanceof GXDLMSDisconnectControl && (arg.getIndex() == 1 || arg.getIndex() == 2))
                || (target instanceof GXDLMSActivityCalendar && arg.getIndex() == 1)
                || (target instanceof GXDLMSSpecialDaysTable && (arg.getIndex() == 1 || arg.getIndex() == 2))
                || (target instanceof GXDLMSScriptTable && arg.getIndex() == 1)
                || (target instanceof GXDLMSProfileGeneric && (arg.getIndex() == 1 || arg.getIndex() == 2))
                || (target instanceof GXDLMSImageTransfer && arg.getIndex() >= 1 && arg.getIndex() <= 4)
                || (target instanceof GXDLMSSecuritySetup && arg.getIndex() == 2)
                || (target instanceof GXDLMSTokenGateway && arg.getIndex() == 1)
                || ("0.0.19.40.0.255".equals(target.getLogicalName()) && arg.getIndex() == 1)
                || ("0.0.128.54.0.255".equals(target.getLogicalName()) && arg.getIndex() == 2);
        return allowed ? MethodAccessMode.ACCESS : MethodAccessMode.NO_ACCESS;
    }

    private boolean handleDcuStructuredRead(String ln, ValueEventArgs arg) {
        switch (ln) {
            case "0.0.96.50.25.255" -> {
                // GetDcuBasicComParam: resendTimes, redialPeriod, redialTimes, onlineMsg, netStandard (1..7)
                gurux.dlms.GXStructure s = new gurux.dlms.GXStructure();
                s.add(new GXUInt8((short) 3));
                s.add(new GXUInt16(60));
                s.add(new GXUInt8((short) 3));
                s.add(new GXUInt16(5));
                s.add(new GXEnum(4)); // 4 = 4G
                arg.setDataType(DataType.STRUCTURE);
                arg.setValue(s);
                arg.setHandled(true);
                emitLog("DOWN", "INFO", "📖", "收到【读 DCU 基本通信参数】-> 返回默认 5 字段结构", null);
                return true;
            }
            case "0.0.96.50.13.255" -> {
                // GetDcuGPRSParam: mainIp(4B), mainPort, backupIp(4B), backupPort, apn, userName, userPsw
                gurux.dlms.GXStructure s = new gurux.dlms.GXStructure();
                s.add(new byte[]{127, 0, 0, 1});
                s.add(new GXUInt16(4059));
                s.add(new byte[]{127, 0, 0, 1});
                s.add(new GXUInt16(6605));
                s.add("internet".getBytes(StandardCharsets.US_ASCII));
                s.add("vmuser".getBytes(StandardCharsets.US_ASCII));
                s.add("vmpass".getBytes(StandardCharsets.US_ASCII));
                arg.setDataType(DataType.STRUCTURE);
                arg.setValue(s);
                arg.setHandled(true);
                emitLog("DOWN", "INFO", "📖", "收到【读 DCU GPRS 参数】-> 返回默认 7 字段结构", null);
                return true;
            }
            case "0.0.96.50.19.255" -> {
                // GetDcuEthernetParam: localIp(4B), subnetMask(4B), gateway(4B)
                gurux.dlms.GXStructure s = new gurux.dlms.GXStructure();
                s.add(new byte[]{(byte) 192, (byte) 168, 1, 100});
                s.add(new byte[]{(byte) 255, (byte) 255, (byte) 255, 0});
                s.add(new byte[]{(byte) 192, (byte) 168, 1, 1});
                arg.setDataType(DataType.STRUCTURE);
                arg.setValue(s);
                arg.setHandled(true);
                emitLog("DOWN", "INFO", "📖", "收到【读 DCU 以太网参数】-> 返回默认 3 字段结构", null);
                return true;
            }
            case "0.1.25.129.0.255" -> {
                // FtpParametersGet: protocolType, uploadEnable, uploadUri, uploadPw, downloadUri, downloadPw
                gurux.dlms.GXStructure s = new gurux.dlms.GXStructure();
                s.add(new GXEnum(1)); // 1 = SFTP
                s.add(Boolean.TRUE);
                s.add("sftp://127.0.0.1:22/upload".getBytes(StandardCharsets.US_ASCII));
                s.add("vmpass".getBytes(StandardCharsets.US_ASCII));
                s.add("sftp://127.0.0.1:22/download".getBytes(StandardCharsets.US_ASCII));
                s.add("vmpass".getBytes(StandardCharsets.US_ASCII));
                arg.setDataType(DataType.STRUCTURE);
                arg.setValue(s);
                arg.setHandled(true);
                emitLog("DOWN", "INFO", "📖", "收到【读 DCU FTP 参数】-> 返回默认 6 字段结构", null);
                return true;
            }
            case "1.0.96.139.0.255" -> {
                // GetNetworkOnlineMeterList: ARRAY of STRUCTURE(meterSn)
                gurux.dlms.GXArray arr = new gurux.dlms.GXArray();
                java.util.List<String> snapshot;
                synchronized (dcuWhiteList) {
                    snapshot = new java.util.ArrayList<>(dcuWhiteList);
                }
                for (String meterSn : snapshot) {
                    gurux.dlms.GXStructure row = new gurux.dlms.GXStructure();
                    row.add(meterSn.getBytes(StandardCharsets.US_ASCII));
                    arr.add(row);
                }
                arg.setDataType(DataType.ARRAY);
                arg.setValue(arr);
                arg.setHandled(true);
                emitLog("DOWN", "INFO", "📋", "收到【读 DCU 在线表列表】-> 返回 " + snapshot.size() + " 块表", null);
                return true;
            }
            case "1.0.96.140.0.255" -> {
                // GetNetWorkTopologyInformation: empty ARRAY by default
                arg.setDataType(DataType.ARRAY);
                arg.setValue(new gurux.dlms.GXArray());
                arg.setHandled(true);
                emitLog("DOWN", "INFO", "📋", "收到【读 DCU 拓扑信息】-> 返回空数组", null);
                return true;
            }
            case "0.1.96.1.151.255" -> {
                // GetDcuGeneralParam (type=26 DCU_LOCATION): latitude, longitude (ASCII OCTET_STRING)
                gurux.dlms.GXStructure s = new gurux.dlms.GXStructure();
                s.add("28.228209".getBytes(StandardCharsets.US_ASCII));
                s.add("112.938814".getBytes(StandardCharsets.US_ASCII));
                arg.setDataType(DataType.STRUCTURE);
                arg.setValue(s);
                arg.setHandled(true);
                emitLog("DOWN", "INFO", "📍", "收到【读 DCU 位置信息】-> 返回默认经纬度", null);
                return true;
            }
            default -> {
                return false;
            }
        }
    }

    private static String extractAsciiString(Object v) {
        if (v == null) return "";
        if (v instanceof byte[] b) return new String(b, StandardCharsets.US_ASCII).trim();
        return String.valueOf(v).trim();
    }

    private void emitLog(String direction, String level, String icon, String summary, String hex) {
        if (listener != null) {
            listener.onLog(direction, level, icon, summary, hex);
        }
    }
}
