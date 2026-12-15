package com.example.events.variants;

import org.springframework.context.event.EventListener;
import org.springframework.core.annotation.Order;
import org.springframework.stereotype.Component;

@Component
public class OrderListeners {

	@OrderEventListener(classes = OrderPlaced.class)
	@Order(5)
	public void onPlaced() {
	}

	@EventListener
	public <E extends OrderEvent> void onAnyOrderEvent(E event) {
	}

}
