#!/usr/bin/python3
# -*- coding: utf-8 -*-
"""Пробна презентація з ефектами — для перевірки показу в «Слові для Android».

Те саме, що збирає самоперевірка «презентація-ефекти» на Mac (Diagnostics+PresentationEffects.swift), плюс дві
дрібниці для Android: напис у фігурі, що з'являється (щоб пройти шлях «прозорість усієї фігури разом»), і
імена «!!» у морфу. П'ять слайдів:

  1. фон; «Заголовок» (білий), «Текст» (жовтий, з написом) — з'являється за клацанням (fade, 0,5 с),
     «Виліт» (зелений) — влітає зліва за клацанням (0,5 с);
  2. перехід «виїзд знизу» (push), 0,6 с; білий прямокутник угорі;
  3. перехід morph (у mc:AlternateContent), 1 с; той самий прямокутник посередині внизу;
  4. вставлений звук (тон 440 Гц, 2 с), грає сам (крок «автоматично»), numSld=5, значок схований;
  5. вставлений ролик (зелений канал росте 0 → 230 за 2 с), грає сам, у рамці посередині слайда.

    tools/make-fx-pptx.py <куди>.pptx
"""
import io
import math
import os
import shutil
import struct
import subprocess
import sys
import tempfile
import wave
import zipfile

REL = "http://schemas.openxmlformats.org/officeDocument/2006/relationships"

PRESENTATION = """<?xml version="1.0" encoding="UTF-8" standalone="yes"?>
<p:presentation xmlns:a="http://schemas.openxmlformats.org/drawingml/2006/main" xmlns:r="%(rel)s" xmlns:p="http://schemas.openxmlformats.org/presentationml/2006/main">
<p:sldIdLst><p:sldId id="256" r:id="rId1"/><p:sldId id="257" r:id="rId2"/><p:sldId id="258" r:id="rId3"/><p:sldId id="259" r:id="rId4"/><p:sldId id="260" r:id="rId5"/></p:sldIdLst>
<p:sldSz cx="12192000" cy="6858000"/></p:presentation>""" % {"rel": REL}

RELS = """<?xml version="1.0" encoding="UTF-8" standalone="yes"?>
<Relationships xmlns="%(rel)s">
<Relationship Id="rId1" Type="%(rel)s/slide" Target="slides/slide1.xml"/>
<Relationship Id="rId2" Type="%(rel)s/slide" Target="slides/slide2.xml"/>
<Relationship Id="rId3" Type="%(rel)s/slide" Target="slides/slide3.xml"/>
<Relationship Id="rId4" Type="%(rel)s/slide" Target="slides/slide4.xml"/>
<Relationship Id="rId5" Type="%(rel)s/slide" Target="slides/slide5.xml"/>
</Relationships>""" % {"rel": REL}

HEADER = """<?xml version="1.0" encoding="UTF-8" standalone="yes"?>
<p:sld xmlns:a="http://schemas.openxmlformats.org/drawingml/2006/main" xmlns:r="%(rel)s" xmlns:p="http://schemas.openxmlformats.org/presentationml/2006/main" xmlns:p14="http://schemas.microsoft.com/office/powerpoint/2010/main" xmlns:mc="http://schemas.openxmlformats.org/markup-compatibility/2006" xmlns:p159="http://schemas.microsoft.com/office/powerpoint/2015/09/main"><p:cSld>""" % {"rel": REL}


def box(ident, name, x, y, w, h, color, text=None):
    body = ""
    if text:
        body = ('<p:txBody><a:bodyPr anchor="ctr"/><a:lstStyle/><a:p><a:pPr algn="ctr"/><a:r><a:rPr lang="uk-UA" sz="4400" b="1"/>'
                '<a:t>%s</a:t></a:r></a:p></p:txBody>' % text)
    return ('<p:sp><p:nvSpPr><p:cNvPr id="%d" name="%s"/><p:cNvSpPr/><p:nvPr/></p:nvSpPr><p:spPr>'
            '<a:xfrm><a:off x="%d" y="%d"/><a:ext cx="%d" cy="%d"/></a:xfrm><a:prstGeom prst="rect"/>'
            '<a:solidFill><a:srgbClr val="%s"/></a:solidFill></p:spPr>%s</p:sp>' % (ident, name, x, y, w, h, color, body))


FADE = """<p:par><p:cTn id="3" fill="hold"><p:stCondLst><p:cond delay="indefinite"/></p:stCondLst><p:childTnLst>
<p:par><p:cTn id="4" fill="hold"><p:stCondLst><p:cond delay="0"/></p:stCondLst><p:childTnLst>
<p:par><p:cTn id="5" presetID="10" presetClass="entr" presetSubtype="0" fill="hold" nodeType="clickEffect">
<p:stCondLst><p:cond delay="0"/></p:stCondLst><p:childTnLst>
<p:set><p:cBhvr><p:cTn id="6" dur="1" fill="hold"><p:stCondLst><p:cond delay="0"/></p:stCondLst></p:cTn>
<p:tgtEl><p:spTgt spid="4"/></p:tgtEl><p:attrNameLst><p:attrName>style.visibility</p:attrName></p:attrNameLst></p:cBhvr>
<p:to><p:strVal val="visible"/></p:to></p:set>
<p:animEffect transition="in" filter="fade"><p:cBhvr><p:cTn id="7" dur="500"/>
<p:tgtEl><p:spTgt spid="4"/></p:tgtEl></p:cBhvr></p:animEffect>
</p:childTnLst></p:cTn></p:par></p:childTnLst></p:cTn></p:par></p:childTnLst></p:cTn></p:par>"""

FLY = """<p:par><p:cTn id="8" fill="hold"><p:stCondLst><p:cond delay="indefinite"/></p:stCondLst><p:childTnLst>
<p:par><p:cTn id="9" fill="hold"><p:stCondLst><p:cond delay="0"/></p:stCondLst><p:childTnLst>
<p:par><p:cTn id="10" presetID="2" presetClass="entr" presetSubtype="8" fill="hold" nodeType="clickEffect">
<p:stCondLst><p:cond delay="0"/></p:stCondLst><p:childTnLst>
<p:set><p:cBhvr><p:cTn id="11" dur="1" fill="hold"><p:stCondLst><p:cond delay="0"/></p:stCondLst></p:cTn>
<p:tgtEl><p:spTgt spid="5"/></p:tgtEl><p:attrNameLst><p:attrName>style.visibility</p:attrName></p:attrNameLst></p:cBhvr>
<p:to><p:strVal val="visible"/></p:to></p:set>
<p:anim calcmode="lin" valueType="num"><p:cBhvr additive="base"><p:cTn id="12" dur="500" fill="hold"/>
<p:tgtEl><p:spTgt spid="5"/></p:tgtEl><p:attrNameLst><p:attrName>ppt_x</p:attrName></p:attrNameLst></p:cBhvr>
<p:tavLst><p:tav tm="0"><p:val><p:strVal val="0-#ppt_w/2"/></p:val></p:tav>
<p:tav tm="100000"><p:val><p:strVal val="#ppt_x"/></p:val></p:tav></p:tavLst></p:anim>
</p:childTnLst></p:cTn></p:par></p:childTnLst></p:cTn></p:par></p:childTnLst></p:cTn></p:par>"""

PLAY = """<p:par><p:cTn id="3" fill="hold"><p:stCondLst><p:cond delay="indefinite"/><p:cond evt="onBegin" delay="0"><p:tn val="2"/></p:cond></p:stCondLst><p:childTnLst>
<p:par><p:cTn id="4" fill="hold"><p:stCondLst><p:cond delay="0"/></p:stCondLst><p:childTnLst>
<p:par><p:cTn id="5" presetID="1" presetClass="mediacall" presetSubtype="0" fill="hold" nodeType="afterEffect">
<p:stCondLst><p:cond delay="0"/></p:stCondLst><p:childTnLst>
<p:cmd type="call" cmd="playFrom(0.0)"><p:cBhvr><p:cTn id="6" dur="1" fill="hold"/><p:tgtEl><p:spTgt spid="%(id)d"/></p:tgtEl></p:cBhvr></p:cmd>
</p:childTnLst></p:cTn></p:par></p:childTnLst></p:cTn></p:par></p:childTnLst></p:cTn></p:par>"""

MEDIA = """<p:%(tag)s><p:cMediaNode vol="50000" numSld="5" showWhenStopped="0"><p:cTn id="20" repeatCount="indefinite" fill="hold" display="0"><p:stCondLst><p:cond delay="indefinite"/></p:stCondLst></p:cTn>
<p:tgtEl><p:spTgt spid="%(id)d"/></p:tgtEl></p:cMediaNode></p:%(tag)s>"""


def timing(steps, media=""):
    return ('<p:timing><p:tnLst><p:par><p:cTn id="1" dur="indefinite" restart="never" nodeType="tmRoot"><p:childTnLst>'
            '<p:seq concurrent="1" nextAc="seek"><p:cTn id="2" dur="indefinite" nodeType="mainSeq"><p:childTnLst>%s</p:childTnLst></p:cTn></p:seq>%s'
            '</p:childTnLst></p:cTn></p:par></p:tnLst></p:timing>' % (steps, media))


def bg(color):
    return '<p:bg><p:bgPr><a:solidFill><a:srgbClr val="%s"/></a:solidFill></p:bgPr></p:bg>' % color


def make_tone(path):
    rate = 22050
    with wave.open(path, "wb") as w:
        w.setnchannels(1)
        w.setsampwidth(2)
        w.setframerate(rate)
        w.writeframes(b"".join(struct.pack("<h", int(8000 * math.sin(2 * math.pi * 440 * i / rate))) for i in range(rate * 2)))


def make_movie(path):
    """320×180, 4 с; зелений канал росте від 0 до 230 за 2 с — за ним видно, що кадри справді змінюються."""
    subprocess.run(["ffmpeg", "-v", "error", "-y", "-f", "lavfi", "-i", "color=c=black:s=320x180:r=24:d=4",
                    "-vf", "format=gbrp,geq=r='0':g='min(230,T*115)':b='0',format=yuv420p",
                    "-c:v", "libx264", "-profile:v", "baseline", "-pix_fmt", "yuv420p", "-movflags", "+faststart", path], check=True)


def build(out):
    tmp = tempfile.mkdtemp(prefix="fx-pptx-")
    try:
        tone = os.path.join(tmp, "tone.wav")
        movie = os.path.join(tmp, "video.mp4")
        make_tone(tone)
        make_movie(movie)
        audio_shape = ('<p:pic><p:nvPicPr><p:cNvPr id="6" name="звук"/><p:cNvPicPr/><p:nvPr><a:audioFile r:link="rId9"/>'
                       '<p:extLst><p:ext uri="{DAA4B4D4-6D71-4841-9C94-3DE7FCFB9230}"><p14:media r:embed="rId9"/></p:ext></p:extLst></p:nvPr></p:nvPicPr>'
                       '<p:blipFill/><p:spPr><a:xfrm><a:off x="100000" y="100000"/><a:ext cx="200000" cy="200000"/></a:xfrm></p:spPr></p:pic>')
        video_shape = ('<p:pic><p:nvPicPr><p:cNvPr id="7" name="ролик"/><p:cNvPicPr/><p:nvPr><a:videoFile r:link="rId8"/>'
                       '<p:extLst><p:ext uri="{DAA4B4D4-6D71-4841-9C94-3DE7FCFB9230}"><p14:media r:embed="rId8"/></p:ext></p:extLst></p:nvPr></p:nvPicPr>'
                       '<p:blipFill/><p:spPr><a:xfrm><a:off x="3048000" y="1714500"/><a:ext cx="6096000" cy="3429000"/></a:xfrm></p:spPr></p:pic>')
        one = (HEADER + bg("203050") + "<p:spTree>" + box(3, "Заголовок", 1219200, 500000, 9753600, 1200000, "FFFFFF")
               + box(4, "Текст", 1219200, 2300000, 9753600, 1400000, "FFC000", "Привіт")
               + box(5, "Виліт", 3000000, 4300000, 6000000, 1500000, "00B050") + "</p:spTree></p:cSld>" + timing(FADE + FLY) + "</p:sld>")
        two = (HEADER + bg("702020") + "<p:spTree>" + box(3, "!!ящик", 1219200, 1500000, 9753600, 1500000, "FFFFFF")
               + "</p:spTree></p:cSld>" + '<p:transition spd="med" p14:dur="600"><p:push dir="u"/></p:transition></p:sld>')
        three = (HEADER + bg("702020") + "<p:spTree>" + box(3, "!!ящик", 4000000, 3500000, 4000000, 2000000, "FFFFFF")
                 + "</p:spTree></p:cSld>"
                 + '<mc:AlternateContent><mc:Choice Requires="p159"><p:transition spd="slow" p14:dur="1000"><p159:morph option="byObject"/></p:transition></mc:Choice>'
                 + '<mc:Fallback><p:transition spd="slow"><p:fade/></p:transition></mc:Fallback></mc:AlternateContent></p:sld>')
        four = (HEADER + bg("105030") + "<p:spTree>" + box(3, "Заголовок", 1219200, 1500000, 9753600, 1500000, "FFFFFF") + audio_shape
                + "</p:spTree></p:cSld>" + timing(PLAY % {"id": 6}, MEDIA % {"tag": "audio", "id": 6}) + "</p:sld>")
        five = (HEADER + bg("000000") + "<p:spTree>" + video_shape + "</p:spTree></p:cSld>"
                + timing(PLAY % {"id": 7}, MEDIA % {"tag": "video", "id": 7}) + "</p:sld>")
        rels4 = ('<?xml version="1.0" encoding="UTF-8" standalone="yes"?><Relationships xmlns="%s">'
                 '<Relationship Id="rId9" Type="%s/audio" Target="../media/tone.wav"/></Relationships>' % (REL, REL))
        rels5 = ('<?xml version="1.0" encoding="UTF-8" standalone="yes"?><Relationships xmlns="%s">'
                 '<Relationship Id="rId8" Type="%s/video" Target="../media/video.mp4"/></Relationships>' % (REL, REL))
        with zipfile.ZipFile(out, "w", zipfile.ZIP_DEFLATED) as z:
            z.writestr("ppt/presentation.xml", PRESENTATION)
            z.writestr("ppt/_rels/presentation.xml.rels", RELS)
            for n, xml in enumerate([one, two, three, four, five], 1):
                z.writestr("ppt/slides/slide%d.xml" % n, xml)
            z.writestr("ppt/slides/_rels/slide4.xml.rels", rels4)
            z.writestr("ppt/slides/_rels/slide5.xml.rels", rels5)
            z.write(movie, "ppt/media/video.mp4", compress_type=zipfile.ZIP_STORED)
            z.write(tone, "ppt/media/tone.wav", compress_type=zipfile.ZIP_STORED)
    finally:
        shutil.rmtree(tmp, ignore_errors=True)


if __name__ == "__main__":
    if len(sys.argv) < 2:
        sys.exit(__doc__)
    build(sys.argv[1])
    print("готово: %s (%d байт)" % (sys.argv[1], os.path.getsize(sys.argv[1])))
