package com.tranche.bakery.feedback;

import com.tranche.bakery.admin.AdminMessage;
import com.tranche.bakery.admin.AdminMessageRepository;
import com.tranche.bakery.customer.Customer;
import lombok.RequiredArgsConstructor;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

@Service
@RequiredArgsConstructor
public class FeedbackService {

    /** Prefix of the stored answer to the delivery feedback question. */
    public static final String DELIVERY_FEEDBACK = "Delivery feedback: ";

    private final FeedbackRepository feedbackRepository;
    private final AdminMessageRepository adminMessageRepository;

    public boolean hasAnsweredDeliveryFeedback(Customer customer) {
        return customer != null && customer.getId() != null
                && feedbackRepository.existsByCustomerIdAndMessageStartingWith(customer.getId(), DELIVERY_FEEDBACK);
    }

    @Transactional
    public void save(Customer customer, String message) {
        Feedback f = new Feedback();
        f.setCustomer(customer);
        f.setMessage(message);
        feedbackRepository.save(f);

        AdminMessage msg = new AdminMessage();
        msg.setCustomer(customer);
        msg.setDirection(AdminMessage.Direction.INBOUND);
        msg.setMessage(message);
        adminMessageRepository.save(msg);
    }
}
