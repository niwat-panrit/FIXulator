package com.npsoftdev.fixsimulator.plugins.connection.internal;

import org.w3c.dom.Document;
import org.w3c.dom.Element;
import org.w3c.dom.Node;
import org.w3c.dom.NodeList;

import javax.xml.XMLConstants;
import javax.xml.parsers.DocumentBuilderFactory;
import javax.xml.transform.OutputKeys;
import javax.xml.transform.TransformerFactory;
import javax.xml.transform.dom.DOMSource;
import javax.xml.transform.stream.StreamResult;
import java.io.IOException;
import java.io.InputStream;
import java.io.StringWriter;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.StandardCopyOption;

/**
 * The FIX 5.0 SP2 data dictionary a market data session parses with.
 *
 * <p>Without a dictionary QuickFIX/J cannot parse repeating groups: every entry of
 * a {@code W} or {@code X} after the first overwrites the one before. With the
 * stock {@code FIX50SP2.xml} it parses them but loses data, because SME sends two
 * fields that dictionary does not place in the entry group:</p>
 * <ul>
 *   <li>{@code AggressorSide (2446)}, added to FIX by an extension pack, in both
 *       {@code W} and {@code X} entries;</li>
 *   <li>{@code TradeID (1003)} in {@code W} entries (FIX 5.0 SP2 has it only in
 *       {@code X}).</li>
 * </ul>
 * <p>It also defines {@code MDSecurityTradingStatus (1682)}, which SME puts in
 * the body of every {@code W}, places it and {@code LastUpdateTime (779)} in the
 * {@code W} body, and {@code TradeDate (75)} in {@code SecurityStatus (f)}. Those
 * three come after any group, so they would survive without the patch; it keeps
 * the dictionary an accurate description of the feed.</p>
 * <p>An entry field the dictionary does not know ends the group early, so every
 * entry after it is lost — exactly the warning in SME's integration notes. This
 * class takes the dictionary that ships inside quickfixj-core, adds those fields,
 * and writes the result to a file, because QuickFIX/J loads dictionaries by path.
 * Deriving it at runtime keeps it in step with the QuickFIX/J version in use.</p>
 */
public final class MarketDataDictionary {

    /** File name of the patched dictionary. */
    public static final String FILE_NAME = "FIX50SP2-marketdata.xml";

    /** Transport dictionary for FIXT.1.1, loaded from quickfixj-core's classpath. */
    public static final String TRANSPORT_DICTIONARY = "FIXT11.xml";

    private static final String SOURCE = "/FIX50SP2.xml";

    private MarketDataDictionary() {}

    /**
     * Returns the patched dictionary in {@code dir}, writing it first if it is
     * missing or differs from what this version of FIXulator would write.
     */
    public static synchronized Path ensure(Path dir) throws IOException {
        Path file = dir.resolve(FILE_NAME);
        byte[] wanted = patchedXml().getBytes(StandardCharsets.UTF_8);
        if (Files.exists(file) && java.util.Arrays.equals(Files.readAllBytes(file), wanted)) {
            return file;
        }
        Files.createDirectories(dir);
        Path tmp = dir.resolve(FILE_NAME + ".tmp");
        Files.write(tmp, wanted);
        Files.move(tmp, file, StandardCopyOption.REPLACE_EXISTING, StandardCopyOption.ATOMIC_MOVE);
        return file;
    }

    /** The patched dictionary as XML text. Package-private for testing. */
    static String patchedXml() throws IOException {
        try (InputStream in = MarketDataDictionary.class.getResourceAsStream(SOURCE)) {
            if (in == null) throw new IOException(SOURCE + " not found on the classpath (quickfixj-core)");
            DocumentBuilderFactory f = DocumentBuilderFactory.newInstance();
            f.setFeature(XMLConstants.FEATURE_SECURE_PROCESSING, true);
            f.setFeature("http://apache.org/xml/features/disallow-doctype-decl", true);
            Document doc = f.newDocumentBuilder().parse(in);

            Element fields = child(doc.getDocumentElement(), "fields");
            addFieldDefinition(doc, fields, "2446", "AggressorSide", "CHAR",
                    new String[][] {{"1", "BUY"}, {"2", "SELL"}});
            addFieldDefinition(doc, fields, "1682", "MDSecurityTradingStatus", "INT",
                    new String[][] {{"2", "TRADING_HALT"}, {"17", "READY_TO_TRADE"},
                            {"18", "NOT_AVAILABLE_FOR_TRADING"}, {"20", "UNKNOWN_OR_INVALID"},
                            {"21", "PRE_OPEN"}});

            Element components = child(doc.getDocumentElement(), "components");
            addToGroup(doc, components, "MDFullGrp", "NoMDEntries", "TradeID");
            addToGroup(doc, components, "MDFullGrp", "NoMDEntries", "AggressorSide");
            addToGroup(doc, components, "MDIncGrp", "NoMDEntries", "AggressorSide");

            // Body fields SME sends after the entries of a W, and in a SecurityStatus.
            Element messages = child(doc.getDocumentElement(), "messages");
            addToMessage(doc, messages, "MarketDataSnapshotFullRefresh", "LastUpdateTime");
            addToMessage(doc, messages, "MarketDataSnapshotFullRefresh", "MDSecurityTradingStatus");
            addToMessage(doc, messages, "SecurityStatus", "TradeDate");

            var t = TransformerFactory.newInstance().newTransformer();
            t.setOutputProperty(OutputKeys.ENCODING, "UTF-8");
            StringWriter out = new StringWriter();
            t.transform(new DOMSource(doc), new StreamResult(out));
            return out.toString();
        } catch (IOException e) {
            throw e;
        } catch (Exception e) {
            throw new IOException("Could not build the market data dictionary: " + e.getMessage(), e);
        }
    }

    private static void addFieldDefinition(Document doc, Element fields, String number, String name,
                                           String type, String[][] values) {
        NodeList all = fields.getElementsByTagName("field");
        for (int i = 0; i < all.getLength(); i++) {
            if (number.equals(((Element) all.item(i)).getAttribute("number"))) return;
        }
        Element field = doc.createElement("field");
        field.setAttribute("number", number);
        field.setAttribute("name", name);
        field.setAttribute("type", type);
        for (String[] v : values) {
            Element value = doc.createElement("value");
            value.setAttribute("enum", v[0]);
            value.setAttribute("description", v[1]);
            field.appendChild(value);
        }
        fields.appendChild(field);
    }

    private static void addToGroup(Document doc, Element components, String component,
                                   String group, String field) {
        Element c = named(components, "component", component);
        Element g = c != null ? named(c, "group", group) : null;
        if (g == null) throw new IllegalStateException("FIX50SP2.xml has no " + component + "/" + group);
        if (named(g, "field", field) == null) g.appendChild(fieldRef(doc, field));
    }

    private static void addToMessage(Document doc, Element messages, String message, String field) {
        Element m = named(messages, "message", message);
        if (m != null && named(m, "field", field) == null) m.appendChild(fieldRef(doc, field));
    }

    private static Element fieldRef(Document doc, String name) {
        Element ref = doc.createElement("field");
        ref.setAttribute("name", name);
        ref.setAttribute("required", "N");
        return ref;
    }

    /** First direct child element of {@code parent} called {@code tag}. */
    private static Element child(Element parent, String tag) {
        for (Node n = parent.getFirstChild(); n != null; n = n.getNextSibling()) {
            if (n instanceof Element e && tag.equals(e.getTagName())) return e;
        }
        throw new IllegalStateException("FIX50SP2.xml has no <" + tag + ">");
    }

    /** First direct child element {@code <tag name="name">} of {@code parent}, or null. */
    private static Element named(Element parent, String tag, String name) {
        for (Node n = parent.getFirstChild(); n != null; n = n.getNextSibling()) {
            if (n instanceof Element e && tag.equals(e.getTagName()) && name.equals(e.getAttribute("name"))) {
                return e;
            }
        }
        return null;
    }
}
