package com.example.events.variants;

import org.springframework.context.PayloadApplicationEvent;
import org.springframework.context.event.EventListener;
import org.springframework.stereotype.Component;

@Component
public class ShippingListeners {

	@EventListener
	public void on(OrderCancelled event) {
	}

	@EventListener
	public void on(Order.Completed event) {
	}

	@EventListener
	public void onCancelledPayload(PayloadApplicationEvent<OrderCancelled> event) {
	}

}
