package com.cholopay.bankcore.service;

import org.springframework.boot.autoconfigure.condition.ConditionalOnProperty;
import org.springframework.scheduling.annotation.Scheduled;
import org.springframework.stereotype.Component;

@Component
@ConditionalOnProperty(name="cholopay.qr-reservations-enabled", havingValue="true")
public class QrInterbankRecoveryScheduler {
    private final QrInterbankRecoveryService recovery;
    public QrInterbankRecoveryScheduler(QrInterbankRecoveryService recovery){this.recovery=recovery;}
    @Scheduled(fixedDelayString="${cholopay.qr-recovery.poll-delay-ms:1000}")
    public void recover(){recovery.recoverOnce();}
}
