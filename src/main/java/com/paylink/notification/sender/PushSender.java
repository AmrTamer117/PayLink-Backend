package com.paylink.notification.sender;

import com.paylink.notification.model.Channel;
import com.paylink.notification.model.Notification;
import lombok.extern.slf4j.Slf4j;
import org.springframework.stereotype.Component;

@Slf4j
@Component
public class PushSender implements ChannelSender {

    @Override
    public Channel supportedChannel() {
        return Channel.PUSH;
    }

    @Override
    public void send(Notification notification) {
        log.info("Delivered PUSH notification id={} to userId={} type={}",
                notification.getId(), notification.getUserId(), notification.getMessageType());
    }
}
