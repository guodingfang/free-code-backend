package com.free.knowledge.parser.confluence;

import org.jsoup.nodes.Element;

import java.util.List;

/**
 * Confluence ac:link / ri:* 链接 → Markdown。
 */
public final class ConfluenceLinkRenderer {

    private ConfluenceLinkRenderer() {
    }

    public interface Delegate {
        Element findDescendant(Element root, String tag);

        String attribute(Element element, String name);

        String renderInlineChildren(Element parent, List<String> warnings);

        String escapeInlineText(String text);

        String renderLinkText(Element link, List<String> warnings);

        String defaultIfBlank(String value, String fallback);
    }

    public static String render(Element link, List<String> warnings, Delegate delegate) {
        Element linkBody = delegate.findDescendant(link, "ac:link-body");
        Element plainBody = delegate.findDescendant(link, "ac:plain-text-link-body");
        String text;
        if (linkBody != null) {
            text = delegate.renderInlineChildren(linkBody, warnings);
        } else if (plainBody != null) {
            text = delegate.escapeInlineText(plainBody.wholeText().strip());
        } else {
            text = delegate.renderLinkText(link, warnings);
        }

        Element url = delegate.findDescendant(link, "ri:url");
        if (url != null && !delegate.attribute(url, "ri:value").isBlank()) {
            return "[" + delegate.defaultIfBlank(text,
                    delegate.escapeInlineText(delegate.attribute(url, "ri:value")))
                    + "](" + delegate.attribute(url, "ri:value") + ")";
        }
        Element page = delegate.findDescendant(link, "ri:page");
        if (page != null) {
            return delegate.defaultIfBlank(text,
                    delegate.escapeInlineText(delegate.attribute(page, "ri:content-title")));
        }
        Element attachment = delegate.findDescendant(link, "ri:attachment");
        if (attachment != null) {
            return delegate.defaultIfBlank(text,
                    delegate.escapeInlineText(delegate.attribute(attachment, "ri:filename")));
        }
        Element user = delegate.findDescendant(link, "ri:user");
        if (user != null) {
            String username = delegate.attribute(user, "ri:username");
            return delegate.defaultIfBlank(text,
                    username.isBlank() ? "" : "@" + delegate.escapeInlineText(username));
        }
        return text;
    }
}
