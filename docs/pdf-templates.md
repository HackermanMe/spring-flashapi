# Custom PDF Templates with JasperReports

## Quick Start

### 1. Add dependency

```xml
<dependency>
    <groupId>net.sf.jasperreports</groupId>
    <artifactId>jasperreports</artifactId>
    <version>7.0.8</version>
</dependency>
<dependency>
    <groupId>net.sf.jasperreports</groupId>
    <artifactId>jasperreports-pdf</artifactId>
    <version>7.0.8</version>
</dependency>
<dependency>
    <groupId>net.sf.jasperreports</groupId>
    <artifactId>jasperreports-jdt</artifactId>
    <version>7.0.8</version>
</dependency>
```

### 2. Create template

Place `.jrxml` in `src/main/resources/flashapi/reports/`:

```
src/main/resources/flashapi/reports/
├── invoices.jrxml      ← For Invoice entity
├── products.jrxml      ← For Product entity
```

**Naming:** Lowercase entity name + `.jrxml`.

### 3. Export

```bash
GET /api/invoices/export?format=pdf
```

FlashAPI auto-detects `invoices.jrxml` and uses it.

---

## Installing Jaspersoft Studio

Download: [https://community.jaspersoft.com/project/jaspersoft-studio](https://community.jaspersoft.com/project/jaspersoft-studio)

**WYSIWYG designer** - drag fields, add logos, preview.

---

## Example Template

### Goal: Branded invoice with logo

**File:** `src/main/resources/flashapi/reports/invoices.jrxml`

```xml
<jasperReport name="invoices" language="java" pageWidth="595" pageHeight="842"
              columnWidth="555" leftMargin="20" rightMargin="20" topMargin="20" bottomMargin="20">

    <!-- FlashAPI parameters -->
    <parameter name="ENTITY_NAME" class="java.lang.String"/>
    <parameter name="RECORD_COUNT" class="java.lang.Integer"/>

    <!-- Entity fields -->
    <field name="id" class="java.lang.Long"/>
    <field name="amount" class="java.math.BigDecimal"/>
    <field name="status" class="java.lang.String"/>

    <!-- Header with logo -->
    <title height="80">
        <element kind="image" x="0" y="0" width="100" height="60">
            <expression><![CDATA["static/logo.png"]]></expression>
        </element>
        <element kind="staticText" x="200" y="20" width="200" height="30" fontSize="18" bold="true" hTextAlign="Center">
            <text><![CDATA[Invoice Report]]></text>
        </element>
        <element kind="textField" x="450" y="50" width="100" height="20" hTextAlign="Right">
            <expression><![CDATA["Total: " + $P{RECORD_COUNT}]]></expression>
        </element>
    </title>

    <!-- Column headers -->
    <columnHeader height="30">
        <element kind="staticText" x="0" y="0" width="100" height="20"><text><![CDATA[ID]]></text></element>
        <element kind="staticText" x="100" y="0" width="150" height="20"><text><![CDATA[Amount]]></text></element>
        <element kind="staticText" x="250" y="0" width="150" height="20"><text><![CDATA[Status]]></text></element>
    </columnHeader>

    <!-- Data rows -->
    <detail>
        <band height="25">
            <element kind="textField" x="0" y="0" width="100" height="20">
                <expression><![CDATA[$F{id}]]></expression>
            </element>
            <element kind="textField" x="100" y="0" width="150" height="20" pattern="#,##0.00">
                <expression><![CDATA[$F{amount}]]></expression>
            </element>
            <element kind="textField" x="250" y="0" width="150" height="20">
                <expression><![CDATA[$F{status}]]></expression>
            </element>
        </band>
    </detail>

    <!-- Footer -->
    <pageFooter height="30">
        <element kind="textField" x="200" y="10" width="150" height="20" hTextAlign="Center">
            <expression><![CDATA["Page " + $V{PAGE_NUMBER}]]></expression>
        </element>
    </pageFooter>
</jasperReport>
```

This is the format of JasperReports 7. A template written for version 6 (with `<reportElement>`) must be opened and saved once with Jaspersoft Studio 7.

Place logo at `src/main/resources/static/logo.png`.

---

## Available Variables

| Parameter | Type | Description |
|-----------|------|-------------|
| `ENTITY_NAME` | `String` | Entity name |
| `RECORD_COUNT` | `Integer` | Total records |

**Usage:**
```xml
<expression><![CDATA[$P{ENTITY_NAME}]]></expression>
```

---

## Field Mapping

| Java Type | JasperReports Type |
|-----------|-------------------|
| `Long`, `Integer` | `java.lang.Long`, `java.lang.Integer` |
| `String` | `java.lang.String` |
| `BigDecimal` | `java.math.BigDecimal` |
| `LocalDateTime` | `java.time.LocalDateTime` |
| `LocalDate` | `java.time.LocalDate` |
| `Boolean` | `java.lang.Boolean` |

**Access:** `$F{fieldName}`

---

## Filters Apply

All query params work with templates:

```bash
GET /api/invoices/export?format=pdf&status=paid&amount.gte=1000&sort=createdAt,desc
```

FlashAPI applies filters before feeding data to your template.

---

## Configuration

```yaml
flashapi:
  export:
    max-rows: 0  # 0 = unlimited
    reports-path: flashapi/reports
```

---

## Troubleshooting

### ❌ Template not found

**Fix:** Check naming - `Invoice` → `invoices.jrxml` (lowercase).

### ❌ Field not found

**Fix:** Use exact entity field names. For nested fields (`author.name`), add a `@Transient` getter:

```java
@Transient
public String getAuthorName() {
    return author != null ? author.getName() : "";
}
```

Use `$F{authorName}` in template.

### ❌ PDF is blank

**Fix:** Set `<detail>` band height > 0:

```xml
<detail>
    <band height="25">  <!-- Must be > 0 -->
```

---

## Default Behavior

No `.jrxml`? FlashAPI generates a clean table layout automatically.

**Use custom template for:** Branded PDFs, customer-facing documents.

---

## Next Steps

- **[Export Guide](export.md)** - CSV/Excel/PDF
- **[Best Practices](best-practices.md)** - patterns
- **[Configuration](configuration.md)** - all settings

---

## Resources

- **JasperReports:** [https://jasperreports.sourceforge.net/](https://jasperreports.sourceforge.net/)
- **Jaspersoft Studio:** [https://community.jaspersoft.com/project/jaspersoft-studio](https://community.jaspersoft.com/project/jaspersoft-studio)
