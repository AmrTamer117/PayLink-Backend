package com.paylink.notification.sender;

import com.paylink.notification.model.Channel;
import com.paylink.notification.model.Notification;
import lombok.extern.slf4j.Slf4j;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.stereotype.Component;

import java.util.concurrent.atomic.AtomicBoolean;

@Slf4j
@Component
public class SmsSender implements ChannelSender {

    private final AtomicBoolean simulatedOutage;

    public SmsSender() {
        this(false);
    }

    @Autowired
    public SmsSender(@Value("${paylink.notification.sms.simulate-outage:false}") boolean simulatedOutage) {
        this.simulatedOutage = new AtomicBoolean(simulatedOutage);
    }

    @Override
    public Channel supportedChannel() {
        return Channel.SMS;
    }

    @Override
    public void send(Notification notification) {
        if (simulatedOutage.get()) {
            throw new IllegalStateException("SMS delivery failed: simulated SMS provider outage");
        }
        log.info("Delivered SMS notification id={} to userId={} type={}",
                notification.getId(), notification.getUserId(), notification.getMessageType());
    }

    public boolean isSimulatedOutage() {
        return simulatedOutage.get();
    }

    public void setSimulatedOutage(boolean outage) {
        simulatedOutage.set(outage);
    }
}
