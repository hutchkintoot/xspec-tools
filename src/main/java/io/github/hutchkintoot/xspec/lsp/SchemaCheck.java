package io.github.hutchkintoot.xspec.lsp;

import java.io.IOException;
import java.io.StringReader;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.List;

import javax.xml.parsers.ParserConfigurationException;
import javax.xml.parsers.SAXParserFactory;

import org.xml.sax.ErrorHandler;
import org.xml.sax.InputSource;
import org.xml.sax.SAXException;
import org.xml.sax.SAXParseException;
import org.xml.sax.XMLReader;

import com.thaiopensource.util.PropertyMapBuilder;
import com.thaiopensource.validate.IncorrectSchemaException;
import com.thaiopensource.validate.Schema;
import com.thaiopensource.validate.ValidateProperty;
import com.thaiopensource.validate.Validator;
import com.thaiopensource.validate.rng.CompactSchemaReader;

/** Validates XSpec documents against XSpec's own RELAX NG schema ({@code src/schemas/xspec.rnc}). */
final class SchemaCheck {

    /** A problem the parser or the schema reports: 1-based line and column, as SAX gives them. */
    record Issue(int line, int column, String message, boolean warning) {}

    private final Schema schema;

    SchemaCheck(Path rnc) throws IOException {
        try {
            schema = CompactSchemaReader.getInstance().createSchema(
                    new InputSource(rnc.toUri().toString()), new PropertyMapBuilder().toPropertyMap());
        } catch (SAXException | IncorrectSchemaException e) {
            throw new IOException("Cannot read the XSpec schema " + rnc + ": " + e.getMessage(), e);
        }
    }

    /** Problems in {@code text}: whether it is well-formed, then whether it is valid. */
    List<Issue> check(String text, String systemId) {
        List<Issue> issues = new ArrayList<>();
        ErrorHandler handler = new ErrorHandler() {
            @Override
            public void warning(SAXParseException e) {
                add(e, true);
            }

            @Override
            public void error(SAXParseException e) {
                add(e, false);
            }

            @Override
            public void fatalError(SAXParseException e) {
                add(e, false);
            }

            private void add(SAXParseException e, boolean warning) {
                issues.add(new Issue(Math.max(1, e.getLineNumber()), Math.max(1, e.getColumnNumber()),
                        e.getMessage(), warning));
            }
        };
        PropertyMapBuilder properties = new PropertyMapBuilder();
        properties.put(ValidateProperty.ERROR_HANDLER, handler);
        Validator validator = schema.createValidator(properties.toPropertyMap());
        try {
            SAXParserFactory factory = SAXParserFactory.newInstance();
            factory.setNamespaceAware(true);
            factory.setFeature("http://apache.org/xml/features/disallow-doctype-decl", false);
            factory.setFeature("http://xml.org/sax/features/external-general-entities", false);
            factory.setFeature("http://xml.org/sax/features/external-parameter-entities", false);
            XMLReader reader = factory.newSAXParser().getXMLReader();
            reader.setContentHandler(validator.getContentHandler());
            reader.setDTDHandler(validator.getDTDHandler());
            reader.setErrorHandler(handler);
            InputSource input = new InputSource(new StringReader(text));
            input.setSystemId(systemId);
            reader.parse(input);
        } catch (SAXParseException e) {
            // already reported through the handler
        } catch (SAXException | IOException | ParserConfigurationException e) {
            issues.add(new Issue(1, 1, String.valueOf(e.getMessage()), false));
        }
        return issues;
    }
}
