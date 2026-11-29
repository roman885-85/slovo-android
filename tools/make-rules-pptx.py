#!/usr/bin/python3
# -*- coding: utf-8 -*-
"""Пробна презентація з правилами показу — для перевірки «Слова для Android» (PptxCheck, fxcheck:rules:…).

Те саме, що збирає самоперевірка «презентація-ефекти» на Mac (Diagnostics+PresentationEffects.swift, rulesFixture):
чотири слайди різних кольорів із написом «Слайд N», у кожного час показу (advTm), другий схований (show="0"), у
властивостях показу (ppt/presProps.xml) — «по колу» (loop="1").

    tools/make-rules-pptx.py <куди>.pptx [час слайда, мс; за умовчанням 400, як на Mac]
"""
import sys
import zipfile

REL = "http://schemas.openxmlformats.org/officeDocument/2006/relationships"
NS = ('xmlns:a="http://schemas.openxmlformats.org/drawingml/2006/main" xmlns:r="%s" '
      'xmlns:p="http://schemas.openxmlformats.org/presentationml/2006/main"' % REL)

CONTENT_TYPES = """<?xml version="1.0" encoding="UTF-8" standalone="yes"?>
<Types xmlns="http://schemas.openxmlformats.org/package/2006/content-types">
<Default Extension="xml" ContentType="application/xml"/>
<Default Extension="rels" ContentType="application/vnd.openxmlformats-package.relationships+xml"/>
</Types>"""

PRESENTATION = """<?xml version="1.0" encoding="UTF-8" standalone="yes"?>
<p:presentation %s>
<p:sldIdLst><p:sldId id="256" r:id="rId1"/><p:sldId id="257" r:id="rId2"/><p:sldId id="258" r:id="rId3"/><p:sldId id="259" r:id="rId4"/></p:sldIdLst>
<p:sldSz cx="12192000" cy="6858000"/></p:presentation>""" % NS

RELS = """<?xml version="1.0" encoding="UTF-8" standalone="yes"?>
<Relationships xmlns="%(rel)s">
<Relationship Id="rId1" Type="%(rel)s/slide" Target="slides/slide1.xml"/>
<Relationship Id="rId2" Type="%(rel)s/slide" Target="slides/slide2.xml"/>
<Relationship Id="rId3" Type="%(rel)s/slide" Target="slides/slide3.xml"/>
<Relationship Id="rId4" Type="%(rel)s/slide" Target="slides/slide4.xml"/>
<Relationship Id="rId9" Type="%(rel)s/presProps" Target="presProps.xml"/>
</Relationships>""" % {"rel": REL}

PROPS = """<?xml version="1.0" encoding="UTF-8" standalone="yes"?>
<p:presentationPr %s><p:showPr loop="1" showNarration="1"><p:present/><p:sldAll/></p:showPr></p:presentationPr>""" % NS


def slide(number, colour, hidden, advance):
    return """<?xml version="1.0" encoding="UTF-8" standalone="yes"?>
<p:sld %s%s><p:cSld>
<p:bg><p:bgPr><a:solidFill><a:srgbClr val="%s"/></a:solidFill><a:effectLst/></p:bgPr></p:bg>
<p:spTree><p:nvGrpSpPr><p:cNvPr id="1" name=""/><p:cNvGrpSpPr/><p:nvPr/></p:nvGrpSpPr><p:grpSpPr/>
<p:sp><p:nvSpPr><p:cNvPr id="2" name="Напис"/><p:cNvSpPr/><p:nvPr/></p:nvSpPr>
<p:spPr><a:xfrm><a:off x="1000000" y="2500000"/><a:ext cx="10000000" cy="1500000"/></a:xfrm><a:prstGeom prst="rect"><a:avLst/></a:prstGeom></p:spPr>
<p:txBody><a:bodyPr/><a:p><a:r><a:rPr lang="uk-UA" sz="6000"/><a:t>Слайд %d</a:t></a:r></a:p></p:txBody></p:sp>
</p:spTree></p:cSld><p:transition advTm="%d"/></p:sld>""" % (NS, ' show="0"' if hidden else "", colour, number, advance)


def main():
    if len(sys.argv) < 2:
        print(__doc__)
        return 2
    advance = int(sys.argv[2]) if len(sys.argv) > 2 else 400
    colours = ["C0392B", "27AE60", "2980B9", "8E44AD"]
    with zipfile.ZipFile(sys.argv[1], "w", zipfile.ZIP_DEFLATED) as z:
        z.writestr("[Content_Types].xml", CONTENT_TYPES)
        z.writestr("ppt/presentation.xml", PRESENTATION)
        z.writestr("ppt/_rels/presentation.xml.rels", RELS)
        z.writestr("ppt/presProps.xml", PROPS)
        for number in range(1, 5):
            z.writestr("ppt/slides/slide%d.xml" % number, slide(number, colours[number - 1], number == 2, advance))
    return 0


if __name__ == "__main__":
    sys.exit(main())
