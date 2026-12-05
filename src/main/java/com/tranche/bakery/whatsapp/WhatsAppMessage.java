package com.tranche.bakery.whatsapp;

import com.fasterxml.jackson.annotation.JsonInclude;
import lombok.*;
import java.util.ArrayList;
import java.util.List;

@JsonInclude(JsonInclude.Include.NON_NULL)
public class WhatsAppMessage {

    // --- Outbound message builders ---

    public static TextMessage text(String to, String body) {
        return new TextMessage(to, new TextBody(body));
    }

    public static InteractiveMessage buttonMessage(String to, String bodyText, List<Button> buttons) {
        if (buttons != null) {
            for (Button button : buttons) {
                if (button.getReply() == null) continue;
                String title = button.getReply().getTitle();
                if (title != null && title.length() > MAX_BUTTON_TITLE_LEN) {
                    button.getReply().setTitle(title.substring(0, MAX_BUTTON_TITLE_LEN).trim());
                }
            }
        }
        var body = new InteractiveBody(bodyText);
        var action = new ButtonAction(buttons);
        return new InteractiveMessage(to, new Interactive("button", body, action));
    }

    // WhatsApp Cloud API rejects interactive-list row titles longer than 24
    // characters (error 131009). Enforce the cap here so no list send can 400,
    // regardless of the data source that built the rows.
    private static final int MAX_ROW_TITLE_LEN = 24;

    // Interactive reply-button titles are capped at 20 characters (error 131009).
    // Truncate defensively so an over-long title can never make the whole message
    // 400 and silently vanish (which previously dropped the order-status screen).
    private static final int MAX_BUTTON_TITLE_LEN = 20;

    public static InteractiveMessage listMessage(String to, String bodyText, String buttonLabel, List<Section> sections) {
        if (sections != null) {
            for (Section section : sections) {
                if (section.getRows() == null) continue;
                for (Row row : section.getRows()) {
                    String title = row.getTitle();
                    if (title != null && title.length() > MAX_ROW_TITLE_LEN) {
                        row.setTitle(title.substring(0, MAX_ROW_TITLE_LEN).trim());
                    }
                }
            }
        }
        var body = new InteractiveBody(bodyText);
        var action = new ListAction(buttonLabel, sections);
        return new InteractiveMessage(to, new Interactive("list", body, action));
    }

    // --- Message types ---

    @Data @AllArgsConstructor
    @JsonInclude(JsonInclude.Include.NON_NULL)
    public static class TextMessage {
        private String messaging_product = "whatsapp";
        private String to;
        private String type = "text";
        private TextBody text;

        TextMessage(String to, TextBody text) {
            this.to = to;
            this.text = text;
        }
    }

    @Data @AllArgsConstructor
    @JsonInclude(JsonInclude.Include.NON_NULL)
    public static class InteractiveMessage {
        private String messaging_product = "whatsapp";
        private String to;
        private String type = "interactive";
        private Interactive interactive;

        InteractiveMessage(String to, Interactive interactive) {
            this.to = to;
            this.interactive = interactive;
        }
    }

    // --- Nested payload types ---

    @Data @AllArgsConstructor
    public static class TextBody {
        private String body;
    }

    @Data @AllArgsConstructor
    @JsonInclude(JsonInclude.Include.NON_NULL)
    public static class Interactive {
        private String type;
        private InteractiveBody body;
        private Object action;
    }

    @Data @AllArgsConstructor
    public static class InteractiveBody {
        private String text;
    }

    @Data @AllArgsConstructor
    public static class ButtonAction {
        private List<Button> buttons;
    }

    @Data @AllArgsConstructor
    public static class ListAction {
        private String button;
        private List<Section> sections;
    }

    @Data @AllArgsConstructor
    @JsonInclude(JsonInclude.Include.NON_NULL)
    public static class Button {
        private String type = "reply";
        private ButtonReply reply;

        public Button(String id, String title) {
            this.reply = new ButtonReply(id, title);
        }
    }

    @Data @AllArgsConstructor
    public static class ButtonReply {
        private String id;
        private String title;
    }

    @Data @AllArgsConstructor
    @JsonInclude(JsonInclude.Include.NON_NULL)
    public static class Section {
        private String title;
        private List<Row> rows;
    }

    @Data @AllArgsConstructor
    @JsonInclude(JsonInclude.Include.NON_NULL)
    public static class Row {
        private String id;
        private String title;
        private String description;

        public Row(String id, String title) {
            this.id = id;
            this.title = title;
            this.description = null;
        }
    }

    @Data @AllArgsConstructor
    @JsonInclude(JsonInclude.Include.NON_NULL)
    public static class ImageMessage {
        private String messaging_product = "whatsapp";
        private String to;
        private String type = "image";
        private ImagePayload image;

        ImageMessage(String to, ImagePayload image) {
            this.to = to;
            this.image = image;
        }
    }

    @Data @AllArgsConstructor
    @JsonInclude(JsonInclude.Include.NON_NULL)
    public static class ImagePayload {
        private String id;
        private String caption;
    }

    public static ImageMessage imageMessage(String to, String mediaId, String caption) {
        return new ImageMessage(to, new ImagePayload(mediaId, caption));
    }

    @Data @AllArgsConstructor
    @JsonInclude(JsonInclude.Include.NON_NULL)
    public static class DocumentMessage {
        private String messaging_product = "whatsapp";
        private String to;
        private String type = "document";
        private DocumentPayload document;

        DocumentMessage(String to, DocumentPayload document) {
            this.to = to;
            this.document = document;
        }
    }

    @Data @AllArgsConstructor
    @JsonInclude(JsonInclude.Include.NON_NULL)
    public static class DocumentPayload {
        private String id;
        private String filename;
        private String caption;
    }

    public static DocumentMessage documentMessage(String to, String mediaId, String filename, String caption) {
        return new DocumentMessage(to, new DocumentPayload(mediaId, filename, caption));
    }

    // --- Template messages (Utility) ---

    /** Approved Authentication template: body OTP and copy-code URL button, NOT a Utility template. */
    public static TemplateMessage authenticationCode(String to, String name, String language, String code) {
        return new TemplateMessage(to, new Template(name, new Language(language), List.of(
                new Component("body", List.of(Parameter.text(code))),
                new Component("button", "url", "0", List.of(Parameter.text(code))))));
    }

    public static TemplateMessage templateMessage(String to, String name, String languageCode,
                                                  List<String> bodyParams, String docMediaId, String docFilename) {
        List<Component> components = new ArrayList<>();
        if (docMediaId != null && !docMediaId.isBlank()) {
            components.add(new Component("header", List.of(Parameter.document(docMediaId, docFilename))));
        }
        if (bodyParams != null && !bodyParams.isEmpty()) {
            List<Parameter> params = new ArrayList<>();
            for (String value : bodyParams) params.add(Parameter.text(value));
            components.add(new Component("body", params));
        }
        return new TemplateMessage(to, new Template(name, new Language(languageCode), components));
    }

    /** Template send with quick-reply buttons — each payload is returned in the webhook when tapped. */
    public static TemplateMessage templateMessage(String to, String name, String languageCode,
                                                  List<String> bodyParams, List<String> buttonPayloads) {
        List<Component> components = new ArrayList<>();
        if (bodyParams != null && !bodyParams.isEmpty()) {
            List<Parameter> params = new ArrayList<>();
            for (String value : bodyParams) params.add(Parameter.text(value));
            components.add(new Component("body", params));
        }
        if (buttonPayloads != null) {
            for (int i = 0; i < buttonPayloads.size(); i++) {
                components.add(new Component("button", "quick_reply", String.valueOf(i),
                        List.of(Parameter.payload(buttonPayloads.get(i)))));
            }
        }
        return new TemplateMessage(to, new Template(name, new Language(languageCode), components));
    }

    /** Marketing-template send: image header + body params + buttons; a null payload is a static URL button. */
    public static TemplateMessage templateMessage(String to, String name, String languageCode,
                                                  ImageParam headerImage, List<String> bodyParams,
                                                  List<String> buttonPayloads) {
        List<Component> components = new ArrayList<>();
        if (headerImage != null) {
            components.add(new Component("header", List.of(Parameter.image(headerImage))));
        }
        if (bodyParams != null && !bodyParams.isEmpty()) {
            List<Parameter> params = new ArrayList<>();
            for (String value : bodyParams) params.add(Parameter.text(value));
            components.add(new Component("body", params));
        }
        if (buttonPayloads != null) {
            for (int i = 0; i < buttonPayloads.size(); i++) {
                if (buttonPayloads.get(i) == null) continue;
                components.add(new Component("button", "quick_reply", String.valueOf(i),
                        List.of(Parameter.payload(buttonPayloads.get(i)))));
            }
        }
        return new TemplateMessage(to, new Template(name, new Language(languageCode), components));
    }

    @Data
    @JsonInclude(JsonInclude.Include.NON_NULL)
    public static class TemplateMessage {
        private String messaging_product = "whatsapp";
        private String to;
        private String type = "template";
        private Template template;

        TemplateMessage(String to, Template template) {
            this.to = to;
            this.template = template;
        }
    }

    @Data @AllArgsConstructor
    @JsonInclude(JsonInclude.Include.NON_NULL)
    public static class Template {
        private String name;
        private Language language;
        private List<Component> components;
    }

    @Data @AllArgsConstructor
    public static class Language {
        private String code;
    }

    @Data
    @JsonInclude(JsonInclude.Include.NON_NULL)
    public static class Component {
        private String type;
        private String sub_type;
        private String index;
        private List<Parameter> parameters;

        Component(String type, List<Parameter> parameters) {
            this.type = type;
            this.parameters = parameters;
        }

        Component(String type, String sub_type, String index, List<Parameter> parameters) {
            this.type = type;
            this.sub_type = sub_type;
            this.index = index;
            this.parameters = parameters;
        }
    }

    @Data
    @JsonInclude(JsonInclude.Include.NON_NULL)
    public static class Parameter {
        private String type;
        private String text;
        private String payload;
        private DocumentParam document;
        private ImageParam image;

        static Parameter text(String value) {
            Parameter p = new Parameter();
            p.type = "text";
            p.text = value;
            return p;
        }

        static Parameter payload(String value) {
            Parameter p = new Parameter();
            p.type = "payload";
            p.payload = value;
            return p;
        }

        static Parameter document(String id, String filename) {
            Parameter p = new Parameter();
            p.type = "document";
            p.document = new DocumentParam(id, filename);
            return p;
        }

        static Parameter image(ImageParam image) {
            Parameter p = new Parameter();
            p.type = "image";
            p.image = image;
            return p;
        }
    }

    /** A template image header: a public HTTPS link, or the id of media uploaded to WhatsApp. */
    @Data @AllArgsConstructor
    @JsonInclude(JsonInclude.Include.NON_NULL)
    public static class ImageParam {
        private String link;
        private String id;

        public static ImageParam ofLink(String link) { return new ImageParam(link, null); }
        public static ImageParam ofMediaId(String id) { return new ImageParam(null, id); }
    }

    @Data @AllArgsConstructor
    @JsonInclude(JsonInclude.Include.NON_NULL)
    public static class DocumentParam {
        private String id;
        private String filename;
    }
}
