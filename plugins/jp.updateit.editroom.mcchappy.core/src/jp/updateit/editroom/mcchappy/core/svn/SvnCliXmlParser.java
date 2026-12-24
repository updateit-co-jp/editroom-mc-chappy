package jp.updateit.editroom.mcchappy.core.svn;

import java.io.ByteArrayInputStream;
import java.time.Instant;
import java.util.ArrayList;
import java.util.List;
import javax.xml.XMLConstants;
import javax.xml.parsers.DocumentBuilderFactory;
import org.w3c.dom.Element;
import org.w3c.dom.Node;
import org.w3c.dom.NodeList;
import jp.updateit.editroom.mcchappy.core.svn.SvnResult.*;

/** Parses only bounded, entity-free Subversion XML. */
public final class SvnCliXmlParser {
    private SvnCliXmlParser() { }
    public static SvnResult parse(SvnOperation op, byte[] xml) throws SvnToolException {
        if (xml.length > SvnOutputLimiter.MAX_RAW_BYTES) throw new SvnToolException("SVN XML exceeds the input limit");
        try {
            DocumentBuilderFactory f = DocumentBuilderFactory.newInstance();
            f.setFeature(XMLConstants.FEATURE_SECURE_PROCESSING,true);
            f.setFeature("http://apache.org/xml/features/disallow-doctype-decl",true);
            f.setFeature("http://xml.org/sax/features/external-general-entities",false);
            f.setFeature("http://xml.org/sax/features/external-parameter-entities",false);
            f.setAttribute(XMLConstants.ACCESS_EXTERNAL_DTD,""); f.setAttribute(XMLConstants.ACCESS_EXTERNAL_SCHEMA,"");
            f.setXIncludeAware(false); f.setExpandEntityReferences(false);
            var builder = f.newDocumentBuilder();
            builder.setErrorHandler(new org.xml.sax.helpers.DefaultHandler() {
                @Override public void fatalError(org.xml.sax.SAXParseException e) throws org.xml.sax.SAXException { throw e; }
                @Override public void error(org.xml.sax.SAXParseException e) throws org.xml.sax.SAXException { throw e; }
            });
            Element root = builder.parse(new ByteArrayInputStream(xml)).getDocumentElement();
            String expectedRoot = switch (op) {
                case LOG -> "log"; case INFO -> "info"; case STATUS -> "status"; case LIST -> "lists";
                case BLAME -> "blame"; case PROPGET, PROPLIST -> "properties"; case DIFF -> "diff";
                default -> throw new SvnToolException("This SVN operation does not return XML");
            };
            if (!expectedRoot.equals(root.getTagName())) throw new SvnToolException("Unexpected SVN XML root for " + op.toolName()
                    + "; expected " + expectedRoot);
            return switch(op) {
            case LOG -> {
                List<LogEntry> out = new ArrayList<>();
                for(Element e:elements(root,"logentry")) {
                    List<ChangedPath> paths = new ArrayList<>();
                    for(Element p:elements(e,"path")) paths.add(new ChangedPath(p.getAttribute("action").charAt(0),p.getTextContent(),attr(p,"copyfrom-path"),number(p,"copyfrom-rev")));
                    out.add(new LogEntry(number(e,"revision"),text(e,"author"),date(e,"date"),text(e,"msg"),List.copyOf(paths)));
                }
                yield new LogResult(List.copyOf(out));
            }
            case INFO -> {
                List<InfoEntry> out = new ArrayList<>();
                for(Element e:elements(root,"entry")) {
                    Element c=first(e,"commit");
                    out.add(new InfoEntry(attr(e,"path"),text(e,"url"),text(e,"root"),text(e,"uuid"),infoRevision(e),attr(e,"kind"),number(c,"revision"),text(c,"author"),date(c,"date"),text(e,"wcroot-abspath")));
                }
                if (out.isEmpty()) throw new SvnToolException("SVN info returned no working-copy information");
                yield new InfoResult(List.copyOf(out));
            }
            case STATUS -> {
                List<StatusEntry> out = new ArrayList<>();
                for(Element e:elements(root,"entry")) {
                    Element w=first(e,"wc-status"), r=first(e,"repos-status"); String item=attr(w,"item");
                    // Directory externals use item=external; file externals have a separate XML attribute.
                    boolean external="external".equals(item)||"true".equals(attr(w,"file-external"));
                    out.add(new StatusEntry(attr(e,"path"),item,attr(w,"props"),first(w,"lock")!=null,"true".equals(attr(w,"switched")),external,"true".equals(attr(w,"tree-conflicted")),attr(r,"item"),number(w,"revision")));
                }
                yield new StatusResult(List.copyOf(out));
            }
            case LIST -> {
                List<ListEntry> out = new ArrayList<>();
                for(Element e:elements(root,"entry")) { Element c=first(e,"commit");
                    String size=text(e,"size");
                    out.add(new ListEntry(text(e,"name"),attr(e,"kind"),size==null?null:Long.valueOf(size),number(c,"revision"),text(c,"author"),date(c,"date")));
                }
                yield new ListResult(List.copyOf(out));
            }
            case BLAME -> {
                List<BlameLine> out = new ArrayList<>();
                for(Element e:elements(root,"entry")) { Element c=first(e,"commit"); out.add(new BlameLine(Integer.parseInt(attr(e,"line-number")),number(c,"revision"),text(c,"author"),"")); }
                yield new BlameResult(List.copyOf(out));
            }
            case PROPGET, PROPLIST -> {
                List<PropEntry> out = new ArrayList<>();
                for(Element target:elements(root,"target")) for(Element p:elements(target,"property")) {
                    if ("base64".equals(attr(p,"encoding"))) throw new SvnToolException("Binary property cannot be displayed as text");
                    out.add(new PropEntry(attr(target,"path"),attr(p,"name"),p.getTextContent()));
                }
                yield new PropListResult(List.copyOf(out));
            }
            case DIFF -> {
                List<SummaryItem> out = new ArrayList<>();
                for(Element p:elements(root,"path")) {
                    String kind=attr(p,"item"); char code=switch(kind) { case "added"->'A';case "deleted"->'D';case "modified"->'M';default->' '; };
                    out.add(new SummaryItem(code,"modified".equals(attr(p,"props")),p.getTextContent()));
                }
                yield new SummaryResult(List.copyOf(out));
            }
            default -> throw new SvnToolException("This SVN operation does not return XML");
            };
        } catch (SvnToolException e) { throw e; }
        catch (Exception e) { throw new SvnToolException("Invalid SVN XML response",e); }
    }
    private static List<Element> elements(Element e,String name) {
        List<Element> out=new ArrayList<>(); if(e==null)return out;
        NodeList nodes=e.getElementsByTagName(name); for(int i=0;i<nodes.getLength();i++) { Node n=nodes.item(i); if(n instanceof Element x)out.add(x); } return out;
    }
    private static Element first(Element e,String name) { var l=elements(e,name);return l.isEmpty()?null:l.getFirst(); }
    private static String text(Element e,String name) { Element x=first(e,name);return x==null?null:x.getTextContent(); }
    private static String attr(Element e,String name) { return e==null||!e.hasAttribute(name)?null:e.getAttribute(name); }
    private static Long number(Element e,String name) { String s=attr(e,name);return s==null||s.isBlank()?null:Long.valueOf(s); }
    /** svn info prints a (localized) sentence instead of a number for an item that has never been committed. */
    private static Long infoRevision(Element entry) {
        String schedule=text(entry,"schedule"),value=attr(entry,"revision");
        if(("add".equals(schedule)||"replace".equals(schedule))&&value!=null&&!value.matches("[0-9]+"))return null;
        return number(entry,"revision");
    }
    private static Instant date(Element e,String name) { String s=text(e,name);return s==null?null:Instant.parse(s); }
}
