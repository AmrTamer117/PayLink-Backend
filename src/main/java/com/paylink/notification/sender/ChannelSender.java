package com.paylink.notification.sender;

import com.paylink.notification.model.Channel;
import com.paylink.notification.model.Notification;

public interface ChannelSender {

    Channel supportedChannel();

    void send(Notification notification);
}
