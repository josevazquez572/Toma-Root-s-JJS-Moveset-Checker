import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

/**
 * Turns JSON text into Java objects. It's a tool, like a library:
 * you don't need to read it, just use it.
 *
 *   { ... }  becomes a Map    (look things up by name:  map.get("DAMAGE"))
 *   [ ... ]  becomes a List   (loop over it)
 *   numbers  become Double,   text becomes String,   true/false become Boolean
 *
 * Use it like this:   Object thing = new Json(someText).parse();
 */
public class Json {
    final String s;
    int i = 0;

    public Json(String s) { this.s = s; }

    public Object parse() {
        Object v = value();
        ws();
        if (i != s.length()) throw error("Unexpected extra text");
        return v;
    }

    IllegalStateException error(String msg) {
        int from = Math.max(0, i - 25), to = Math.min(s.length(), i + 25);
        return new IllegalStateException(msg + " at position " + i + ": ..."
                + s.substring(from, to).replace("\n", " ") + "...");
    }

    void ws() {
        while (i < s.length() && Character.isWhitespace(s.charAt(i))) i++;
    }

    void expect(char c) {
        if (i >= s.length() || s.charAt(i) != c) throw error("Expected '" + c + "'");
        i++;
    }

    char next() {
        if (i >= s.length()) throw error("Text ended too early");
        return s.charAt(i);
    }

    Object value() {
        ws();
        char c = next();
        if (c == '{') return object();
        if (c == '[') return array();
        if (c == '"') return string();
        if (s.startsWith("true", i)) { i += 4; return Boolean.TRUE; }
        if (s.startsWith("false", i)) { i += 5; return Boolean.FALSE; }
        if (s.startsWith("null", i)) { i += 4; return null; }
        return number();
    }

    Map<String, Object> object() {
        Map<String, Object> m = new LinkedHashMap<>();
        expect('{');
        ws();
        if (next() == '}') { i++; return m; }
        while (true) {
            ws();
            String key = string();
            ws();
            expect(':');
            m.put(key, value());
            ws();
            char c = next();
            i++;
            if (c == '}') return m;
            if (c != ',') { i--; throw error("Expected ',' or '}'"); }
        }
    }

    List<Object> array() {
        List<Object> list = new ArrayList<>();
        expect('[');
        ws();
        if (next() == ']') { i++; return list; }
        while (true) {
            list.add(value());
            ws();
            char c = next();
            i++;
            if (c == ']') return list;
            if (c != ',') { i--; throw error("Expected ',' or ']'"); }
        }
    }

    String string() {
        expect('"');
        StringBuilder sb = new StringBuilder();
        while (true) {
            char c = next();
            i++;
            if (c == '"') break;
            if (c == '\\') {
                char e = next();
                i++;
                switch (e) {
                    case 'n': sb.append('\n'); break;
                    case 't': sb.append('\t'); break;
                    case 'r': sb.append('\r'); break;
                    case 'b': sb.append('\b'); break;
                    case 'f': sb.append('\f'); break;
                    case 'u':
                        sb.append((char) Integer.parseInt(s.substring(i, i + 4), 16));
                        i += 4;
                        break;
                    default: sb.append(e);   // \" \\ \/
                }
            } else {
                sb.append(c);
            }
        }
        return sb.toString();
    }

    Double number() {
        int start = i;
        while (i < s.length() && "+-0123456789.eE".indexOf(s.charAt(i)) >= 0) i++;
        if (start == i) throw error("Unexpected character '" + s.charAt(i) + "'");
        return Double.parseDouble(s.substring(start, i));
    }
}