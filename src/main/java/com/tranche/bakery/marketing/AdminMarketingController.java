package com.tranche.bakery.marketing;

import java.io.IOException;
import java.util.List;

import org.springframework.stereotype.Controller;
import org.springframework.ui.Model;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RequestParam;
import org.springframework.web.multipart.MultipartFile;
import org.springframework.web.servlet.mvc.support.RedirectAttributes;

import lombok.RequiredArgsConstructor;
import lombok.extern.slf4j.Slf4j;

@Controller
@RequiredArgsConstructor
@Slf4j
@RequestMapping("/admin/marketing")
public class AdminMarketingController {

    static final long MAX_UPLOAD_BYTES = 5L * 1024 * 1024;

    private final MarketingService marketingService;
    private final MarketingPhotos marketingPhotos;

    @GetMapping
    public String list(@RequestParam(required = false) Long campaign, Model model) {
        List<MarketingCampaign> campaigns = marketingService.campaigns();
        List<MarketingCampaign> active = campaigns.stream().filter(MarketingCampaign::isActive).toList();
        MarketingCampaign selected = active.stream().filter(c -> c.getId().equals(campaign)).findFirst()
                .orElse(active.isEmpty() ? null : active.get(0));
        model.addAttribute("campaigns", campaigns);
        model.addAttribute("activeCampaigns", active);
        model.addAttribute("selected", selected);
        model.addAttribute("customers", marketingService.audience());
        model.addAttribute("lastSent", marketingService.lastSent(selected == null ? null : selected.getId()));
        model.addAttribute("photoGroups", marketingPhotos.byGroup());
        model.addAttribute("defaultInGallery", selected != null && marketingPhotos.contains(selected.getDefaultImageUrl()));
        model.addAttribute("layouts", MarketingCampaign.ButtonLayout.values());
        return "admin/marketing";
    }

    @PostMapping("/send")
    public String send(@RequestParam Long campaignId,
                       @RequestParam(required = false) List<Long> customerIds,
                       @RequestParam(defaultValue = "gallery") String photoSource,
                       @RequestParam(required = false) String galleryUrl,
                       @RequestParam(required = false) String imageUrl,
                       @RequestParam(required = false) MultipartFile imageFile,
                       RedirectAttributes ra) {
        String back = "redirect:/admin/marketing?campaign=" + campaignId;
        if (customerIds == null || customerIds.isEmpty()) {
            ra.addFlashAttribute("error", "Select at least one customer to message.");
            return back;
        }
        try {
            MarketingService.HeaderImage image = switch (photoSource) {
                case "gallery" -> {
                    if (galleryUrl == null || !marketingPhotos.contains(galleryUrl))
                        throw new IllegalArgumentException("Pick a photo from the website gallery.");
                    yield MarketingService.HeaderImage.link(galleryUrl);
                }
                case "url" -> MarketingService.HeaderImage.link(MarketingService.httpsUrl(imageUrl));
                case "upload" -> uploaded(imageFile);
                default -> throw new IllegalArgumentException("Choose where the photo comes from.");
            };
            MarketingService.BroadcastResult r = marketingService.broadcast(campaignId, customerIds, image);
            ra.addFlashAttribute("flash", "Broadcast complete: " + r.sent() + " sent, "
                    + r.skipped() + " skipped (opted out), " + r.failed() + " failed.");
        } catch (IllegalArgumentException e) {
            ra.addFlashAttribute("error", e.getMessage());
        }
        return back;
    }

    @PostMapping("/customers/{id}/opt-in")
    public String optIn(@PathVariable Long id, @RequestParam(required = false) Long campaign, RedirectAttributes ra) {
        try {
            var c = marketingService.optIn(id);
            ra.addFlashAttribute("flash", (c.getName() != null ? c.getName() : c.getPhone()) + " will get promotions again.");
        } catch (IllegalArgumentException e) {
            ra.addFlashAttribute("error", e.getMessage());
        }
        return campaign == null ? "redirect:/admin/marketing" : "redirect:/admin/marketing?campaign=" + campaign;
    }

    @PostMapping("/campaigns")
    public String create(CampaignParams p, RedirectAttributes ra) {
        return save(null, p, ra);
    }

    @PostMapping("/campaigns/{id}")
    public String update(@PathVariable Long id, CampaignParams p, RedirectAttributes ra) {
        return save(id, p, ra);
    }

    /** Form fields for a message type; an unticked checkbox sends nothing, so a missing active means false. */
    public record CampaignParams(String title, String templateName, String languageCode, String bodyPreview,
                                 MarketingCampaign.ButtonLayout buttonLayout, String defaultImageUrl, Boolean active) { }

    private String save(Long id, CampaignParams p, RedirectAttributes ra) {
        try {
            MarketingCampaign saved = marketingService.saveCampaign(id, new MarketingService.CampaignForm(p.title(),
                    p.templateName(), p.languageCode(), p.bodyPreview(), p.buttonLayout(), p.defaultImageUrl(), Boolean.TRUE.equals(p.active())));
            ra.addFlashAttribute("flash", "Saved message type '" + saved.getTitle() + "'.");
            return "redirect:/admin/marketing?campaign=" + saved.getId();
        } catch (IllegalArgumentException e) {
            ra.addFlashAttribute("error", e.getMessage());
            return id == null ? "redirect:/admin/marketing" : "redirect:/admin/marketing?campaign=" + id;
        }
    }

    private MarketingService.HeaderImage uploaded(MultipartFile file) {
        if (file == null || file.isEmpty()) throw new IllegalArgumentException("Choose a photo to upload.");
        if (file.getSize() > MAX_UPLOAD_BYTES) throw new IllegalArgumentException("The photo must be 5 MB or smaller.");
        byte[] bytes;
        try {
            bytes = file.getBytes();
        } catch (IOException e) {
            throw new IllegalArgumentException("Could not read the uploaded photo.");
        }
        String mime;
        if (startsWith(bytes, 0xFF, 0xD8, 0xFF)) mime = "image/jpeg";
        else if (startsWith(bytes, 0x89, 0x50, 0x4E, 0x47)) mime = "image/png";
        else throw new IllegalArgumentException("Upload a JPEG or PNG photo.");
        String name = file.getOriginalFilename() == null ? "photo" : file.getOriginalFilename().replaceAll("[^A-Za-z0-9._ -]", "_");
        try {
            return marketingService.uploadImage(bytes, name, mime);
        } catch (RuntimeException e) {
            log.warn("Marketing photo upload failed", e);
            throw new IllegalArgumentException("WhatsApp did not accept the photo. Nothing was sent; try again or use a link.");
        }
    }

    private static boolean startsWith(byte[] bytes, int... prefix) {
        if (bytes.length < prefix.length) return false;
        for (int i = 0; i < prefix.length; i++) {
            if (bytes[i] != (byte) prefix[i]) return false;
        }
        return true;
    }
}
