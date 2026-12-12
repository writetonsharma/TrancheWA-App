package com.tranche.bakery.admin;

import com.tranche.bakery.customer.Addresses;
import com.tranche.bakery.customer.Customer;
import com.tranche.bakery.customer.CustomerRepository;
import com.tranche.bakery.customer.PhoneNumbers;
import com.tranche.bakery.order.DeliveryRules;
import com.tranche.bakery.order.FulfillmentType;
import com.tranche.bakery.order.Order;
import com.tranche.bakery.order.OrderRepository;
import com.tranche.bakery.whatsapp.CustomerNotifier;
import com.tranche.bakery.whatsapp.SendOutcome;
import lombok.RequiredArgsConstructor;
import org.springframework.stereotype.Controller;
import org.springframework.ui.Model;
import org.springframework.web.bind.annotation.*;
import org.springframework.web.servlet.mvc.support.RedirectAttributes;

import java.time.LocalDate;
import java.time.ZoneId;
import java.util.ArrayList;
import java.util.List;

@Controller
@RequiredArgsConstructor
@RequestMapping("/admin/customers")
public class AdminCustomersController {

    private static final ZoneId IST = ZoneId.of("Asia/Kolkata");

    private final CustomerRepository customerRepository;
    private final OrderRepository orderRepository;
    private final CustomerNotifier customerNotifier;
    private final PinRequestService pinRequests;

    @GetMapping
    public String list(@RequestParam(required = false) String q, Model model) {
        List<Customer> customers;
        if (q != null && !q.isBlank()) {
            customers = customerRepository.findByPhoneContainingOrNameContainingIgnoreCase(q.trim(), q.trim());
        } else {
            customers = customerRepository.findAllByOrderByCreatedAtDesc();
        }
        model.addAttribute("customers", customers);
        model.addAttribute("q", q);
        return "admin/customers";
    }

    @GetMapping("/{id}")
    public String detail(@PathVariable Long id, Model model, RedirectAttributes redirectAttributes) {
        Customer customer = customerRepository.findById(id).orElse(null);
        if (customer == null) {
            redirectAttributes.addFlashAttribute("error", "Customer not found.");
            return "redirect:/admin/customers";
        }
        model.addAttribute("customer", customer);
        model.addAttribute("pinUrl", AdminOrderView.mapsUrl(customer));
        return "admin/customer-detail";
    }

    @PostMapping("/{id}")
    public String update(@PathVariable Long id,
                         @RequestParam(required = false) String name,
                         @RequestParam(required = false) String phone,
                         @RequestParam(required = false) String deliveryArea,
                         @RequestParam(required = false) String deliveryAddress,
                         @RequestParam(required = false) String locationLat,
                         @RequestParam(required = false) String locationLng,
                         @RequestParam(defaultValue = "false") boolean applyToUpcoming,
                         RedirectAttributes redirectAttributes) {
        Customer customer = customerRepository.findById(id).orElse(null);
        if (customer == null) {
            redirectAttributes.addFlashAttribute("error", "Customer not found.");
            return "redirect:/admin/customers";
        }
        String cleanName = blankToNull(name), cleanArea = blankToNull(deliveryArea);
        if ((cleanName != null && cleanName.length() > 100) || (cleanArea != null && cleanArea.length() > 100)) {
            redirectAttributes.addFlashAttribute("error",
                    "Name and delivery area must be 100 characters or fewer. Nothing was saved.");
            return "redirect:/admin/customers/" + id;
        }
        java.math.BigDecimal[] pin;
        try {
            pin = MapPin.parse(locationLat, locationLng);
        } catch (IllegalArgumentException e) {
            redirectAttributes.addFlashAttribute("error", e.getMessage());
            return "redirect:/admin/customers/" + id;
        }

        // Phone is the WhatsApp identity key. Only accept a change to a number not already
        // in use by another customer, so we never merge two people onto one conversation.
        String newPhone = PhoneNumbers.normalize(phone);
        if (!newPhone.isEmpty() && !newPhone.equals(customer.getPhone())) {
            var clash = customerRepository.findByPhone(newPhone).orElse(null);
            if (clash != null && !clash.getId().equals(customer.getId())) {
                redirectAttributes.addFlashAttribute("error",
                        "Phone " + newPhone + " already belongs to another customer.");
                return "redirect:/admin/customers/" + id;
            }
            customer.setPhone(newPhone);
        }

        customer.setName(cleanName);
        customer.setDeliveryArea(cleanArea);
        customer.setDeliveryAddress(blankToNull(deliveryAddress));
        if (locationLat != null || locationLng != null) {
            customer.setLocationLat(pin[0]);
            customer.setLocationLng(pin[1]);
        }
        customerRepository.save(customer);

        String message = "Customer details updated.";
        if (applyToUpcoming && pin[0] != null) {
            message += applyPinToUpcomingOrders(customer);
        }
        redirectAttributes.addFlashAttribute("flash", message);
        return "redirect:/admin/customers/" + id;
    }

    // Only orders going to the saved address get the pin; one bound elsewhere keeps its own.
    private String applyPinToUpcomingOrders(Customer customer) {
        List<Order> applied = new ArrayList<>();
        int otherAddress = 0;
        for (Order order : orderRepository.findAllByCustomerIdAndStatusInAndDeliveryDateGreaterThanEqual(
                customer.getId(), DeliveryRules.capacityStatuses(), LocalDate.now(IST))) {
            if (order.getFulfillmentType() == FulfillmentType.PICKUP) continue;
            if (order.getDeliveryAddress() != null
                    && !Addresses.same(order.getDeliveryAddress(), customer.getDeliveryAddress())) {
                otherAddress++;
                continue;
            }
            order.setLocationLat(customer.getLocationLat());
            order.setLocationLng(customer.getLocationLng());
            applied.add(order);
        }
        orderRepository.saveAll(applied);
        String result = applied.isEmpty() ? " No upcoming orders to update."
                : " Pin applied to " + applied.size() + " upcoming order" + (applied.size() == 1 ? "" : "s") + ".";
        if (otherAddress > 0) {
            result += " " + otherAddress + " upcoming order" + (otherAddress == 1 ? " goes" : "s go")
                    + " to a different address and kept its own pin.";
        }
        return result;
    }

    // Adjust account credit: positive amount adds (e.g. an overpayment), negative removes (e.g. a
    // refund handled outside the app). Never goes below zero.
    @PostMapping("/{id}/credit")
    public String adjustCredit(@PathVariable Long id,
                               @RequestParam String amount,
                               @RequestParam(defaultValue = "false") boolean notify,
                               RedirectAttributes redirectAttributes) {
        Customer customer = customerRepository.findById(id).orElse(null);
        if (customer == null) {
            redirectAttributes.addFlashAttribute("error", "Customer not found.");
            return "redirect:/admin/customers";
        }
        java.math.BigDecimal delta;
        try {
            delta = new java.math.BigDecimal(amount.trim());
        } catch (RuntimeException e) {
            redirectAttributes.addFlashAttribute("error", "Enter a valid amount (e.g. 65 to add, -65 to remove).");
            return "redirect:/admin/customers/" + id;
        }
        java.math.BigDecimal bal = customer.getCreditBalance() == null
                ? java.math.BigDecimal.ZERO : customer.getCreditBalance();
        java.math.BigDecimal newBal = bal.add(delta);
        if (newBal.signum() < 0) newBal = java.math.BigDecimal.ZERO;
        customer.setCreditBalance(newBal);
        customerRepository.save(customer);
        String message = "Credit updated. New balance: \u20b9" + newBal + ".";
        if (notify && delta.signum() > 0) {
            SendOutcome outcome = customerNotifier.creditAdded(customer, delta, newBal);
            message += outcome == SendOutcome.SENT ? " The customer was told on WhatsApp."
                    : " The WhatsApp message could not be sent (" + outcome + ").";
        }
        redirectAttributes.addFlashAttribute("flash", message);
        return "redirect:/admin/customers/" + id;
    }

    @PostMapping("/{id}/request-pin")
    public String requestPin(@PathVariable Long id, RedirectAttributes redirectAttributes) {
        Customer customer = customerRepository.findById(id).orElse(null);
        if (customer == null) {
            redirectAttributes.addFlashAttribute("error", "Customer not found.");
            return "redirect:/admin/customers";
        }
        switch (pinRequests.request(customer)) {
            case SENT -> redirectAttributes.addFlashAttribute("flash",
                    "Pin request sent. When they share a location on WhatsApp, it is saved to their account.");
            case BUSY -> redirectAttributes.addFlashAttribute("error",
                    "The customer is in the middle of a payment in chat. Try again after it is settled.");
            case NO_PHONE -> redirectAttributes.addFlashAttribute("error", "This customer has no WhatsApp number.");
            case NOT_SENT -> redirectAttributes.addFlashAttribute("error",
                    "The WhatsApp message could not be sent. Outside the 24-hour window it needs the approved "
                            + "delivery_pin_request template.");
        }
        return "redirect:/admin/customers/" + id;
    }

    private String blankToNull(String value) {
        return (value == null || value.isBlank()) ? null : value.trim();
    }
}
