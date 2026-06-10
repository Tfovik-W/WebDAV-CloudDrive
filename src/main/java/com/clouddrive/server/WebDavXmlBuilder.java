package com.clouddrive.server;

import com.clouddrive.vfs.model.VfsNode;
import java.time.ZoneId;
import java.time.format.DateTimeFormatter;
import java.util.List;
import java.util.Locale;

public class WebDavXmlBuilder {

    private static final DateTimeFormatter HTTP_DATE_FORMATTER = DateTimeFormatter
            .ofPattern("EEE, dd MMM yyyy HH:mm:ss z", Locale.ENGLISH)
            .withZone(ZoneId.of("GMT"));

    public static String buildMultiStatus(List<VfsNode> nodes) {
        StringBuilder xml = new StringBuilder();
        xml.append("<?xml version=\"1.0\" encoding=\"utf-8\" ?>\n");
        xml.append("<D:multistatus xmlns:D=\"DAV:\">\n");

        for (VfsNode node : nodes) {
            String href = buildHref(node);
            String lastModifiedStr = node.lastModified() != null 
                ? HTTP_DATE_FORMATTER.format(node.lastModified().atZone(ZoneId.systemDefault())) 
                : HTTP_DATE_FORMATTER.format(java.time.Instant.EPOCH);
            
            xml.append("  <D:response>\n");
            xml.append("    <D:href>").append(escapeXml(href)).append("</D:href>\n");
            xml.append("    <D:propstat>\n");
            xml.append("      <D:prop>\n");
            
            xml.append("        <D:displayname>").append(escapeXml(node.name())).append("</D:displayname>\n");
            
            if (node.isDirectory()) {
                xml.append("        <D:resourcetype><D:collection/></D:resourcetype>\n");
                // WebDAV specifications recommend not including getcontentlength for directories or setting it to 0
            } else {
                xml.append("        <D:resourcetype/>\n");
                xml.append("        <D:getcontentlength>").append(node.size()).append("</D:getcontentlength>\n");
            }
            
            xml.append("        <D:getlastmodified>").append(lastModifiedStr).append("</D:getlastmodified>\n");
            
            xml.append("      </D:prop>\n");
            xml.append("      <D:status>HTTP/1.1 200 OK</D:status>\n");
            xml.append("    </D:propstat>\n");
            xml.append("  </D:response>\n");
        }

        xml.append("</D:multistatus>\n");
        return xml.toString();
    }

    private static String buildHref(VfsNode node) {
        String href = node.path();
        
        // URL escape spaces and common special characters
        href = href.replace(" ", "%20");
        
        if (node.isDirectory() && !href.endsWith("/")) {
            href += "/";
        }
        
        // Ensure path starts with a slash
        if (!href.startsWith("/")) {
            href = "/" + href;
        }
        
        return href;
    }

    private static String escapeXml(String input) {
        if (input == null) return "";
        return input.replace("&", "&amp;")
                    .replace("<", "&lt;")
                    .replace(">", "&gt;")
                    .replace("\"", "&quot;")
                    .replace("'", "&apos;");
    }
}
