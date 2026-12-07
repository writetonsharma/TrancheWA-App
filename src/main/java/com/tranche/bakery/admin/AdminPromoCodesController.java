package com.tranche.bakery.admin;

import java.math.BigDecimal;
import java.time.LocalDate;
import java.time.ZoneId;
import java.util.HashMap;
import java.util.List;
import java.util.Map;

import org.springframework.format.annotation.DateTimeFormat;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.stereotype.Controller;
import org.springframework.ui.Model;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RequestParam;
import org.springframework.web.servlet.mvc.support.RedirectAttributes;

import com.tranche.bakery.offer.PromoCode;
import com.tranche.bakery.offer.PromoCodeRepository;

import lombok.RequiredArgsConstructor;

/**
 * Website promo codes (one per campaign, e.g. INSTA10). Codes are never shown on the site;
 * a customer types one at checkout and pays the lower of their usual price and the code price.
 */
@Controller
@RequiredArgsConstructor
@RequestMapping("/admin/promo-codes")
public class AdminPromoCodesController {

    private static final ZoneId IST = ZoneId.of("Asia/Kolkata");
    private static final String PAID = "('CONFIRMED','IN_BAKING','OUT_FOR_DELIVERY','COMPLETED')";

    private final PromoCodeRepository promoCodes;
    private final JdbcTemplate jdbc;

    public record Stats(long orders, BigDecimal revenue, BigDecimal discount, long newCustomers) {
        static final Stats NONE = new Stats(0, BigDecimal.ZERO, BigDecimal.ZERO, 0);
    }

    public record Row(PromoCode promo, boolean live, Stats stats) { }

    @GetMapping
    public String list(Model model) {
        LocalDate today = LocalDate.now(IST);
        Map<String, Stats> stats = new HashMap<>();
        jdbc.query("""
                SELECT o.promo_code, COUNT(*) AS orders, COALESCE(SUM(o.total_amount),0) AS revenue,
                       COALESCE(SUM(o.discount_amount),0) AS discount,
                       COUNT(DISTINCT o.customer_id) FILTER (WHERE NOT EXISTS (
                           SELECT 1 FROM orders p WHERE p.customer_id = o.customer_id AND p.id < o.id
                           AND p.status IN %s)) AS new_customers
                FROM orders o WHERE o.promo_code IS NOT NULL AND o.status IN %s
                GROUP BY o.promo_code
                """.formatted(PAID, PAID), rs -> {
            stats.put(rs.getString(1), new Stats(rs.getLong(2), rs.getBigDecimal(3), rs.getBigDecimal(4), rs.getLong(5)));
        });
        List<Row> rows = promoCodes.findAllByOrderByEndsOnDescCodeAsc().stream()
                .map(p -> new Row(p, p.isLiveOn(today), stats.getOrDefault(p.getCode(), Stats.NONE)))
                .toList();
        model.addAttribute("rows", rows);
        model.addAttribute("today", today);
        return "admin/promo-codes";
    }

    @PostMapping("/create")
    public String create(@RequestParam String code, @RequestParam(required = false) BigDecimal percent,
                         @RequestParam(required = false) @DateTimeFormat(iso = DateTimeFormat.ISO.DATE) LocalDate endsOn,
                         @RequestParam(required = false) String note,
                         @RequestParam(defaultValue = "false") boolean includesFullPrice, RedirectAttributes ra) {
        String normalized = PromoCode.normalize(code);
        String problem = normalized == null
                ? "Code must be 3-20 letters, digits or dashes, starting with a letter or digit."
                : validate(percent, endsOn);
        if (problem == null && promoCodes.findByCode(normalized).isPresent()) {
            problem = "Code " + normalized + " already exists. Edit it below instead.";
        }
        if (problem != null) {
            ra.addFlashAttribute("error", problem);
            return "redirect:/admin/promo-codes";
        }
        PromoCode promo = new PromoCode();
        promo.setCode(normalized);
        promo.setPercent(percent);
        promo.setEndsOn(endsOn);
        promo.setNote(cleanNote(note));
        promo.setIncludesFullPrice(includesFullPrice);
        promoCodes.save(promo);
        ra.addFlashAttribute("flash", "Created " + normalized + ".");
        return "redirect:/admin/promo-codes";
    }

    @PostMapping("/update/{id}")
    public String update(@PathVariable Long id, @RequestParam(required = false) BigDecimal percent,
                         @RequestParam(required = false) @DateTimeFormat(iso = DateTimeFormat.ISO.DATE) LocalDate endsOn,
                         @RequestParam(required = false) String note,
                         @RequestParam(defaultValue = "false") boolean includesFullPrice, RedirectAttributes ra) {
        PromoCode promo = promoCodes.findById(id).orElse(null);
        if (promo == null) {
            ra.addFlashAttribute("error", "Promo code not found.");
            return "redirect:/admin/promo-codes";
        }
        String problem = validate(percent, endsOn);
        if (problem != null) {
            ra.addFlashAttribute("error", problem);
            return "redirect:/admin/promo-codes";
        }
        promo.setPercent(percent);
        promo.setEndsOn(endsOn);
        promo.setNote(cleanNote(note));
        promo.setIncludesFullPrice(includesFullPrice);
        promoCodes.save(promo);
        ra.addFlashAttribute("flash", "Updated " + promo.getCode() + ".");
        return "redirect:/admin/promo-codes";
    }

    @PostMapping("/toggle/{id}")
    public String toggle(@PathVariable Long id, RedirectAttributes ra) {
        PromoCode promo = promoCodes.findById(id).orElse(null);
        if (promo == null) {
            ra.addFlashAttribute("error", "Promo code not found.");
            return "redirect:/admin/promo-codes";
        }
        promo.setActive(!promo.isActive());
        promoCodes.save(promo);
        ra.addFlashAttribute("flash", promo.getCode() + " is now " + (promo.isActive() ? "ON" : "OFF") + ".");
        return "redirect:/admin/promo-codes";
    }

    private static String validate(BigDecimal percent, LocalDate endsOn) {
        if (percent == null || percent.signum() <= 0 || percent.compareTo(BigDecimal.valueOf(100)) >= 0
                || percent.scale() > 2) {
            return "Percent must be more than 0 and less than 100 (up to 2 decimals).";
        }
        if (endsOn == null) return "Choose the last day the code works.";
        return null;
    }

    private static String cleanNote(String note) {
        if (note == null || note.isBlank()) return null;
        String trimmed = note.strip();
        return trimmed.length() > 200 ? trimmed.substring(0, 200) : trimmed;
    }
}
