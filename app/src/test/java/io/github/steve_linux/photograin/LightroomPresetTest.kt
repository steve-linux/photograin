// SPDX-License-Identifier: GPL-3.0-or-later
package io.github.steve_linux.photograin

import io.github.steve_linux.photograin.model.CurveChannel
import io.github.steve_linux.photograin.model.HslBand
import io.github.steve_linux.photograin.model.LightroomPreset
import io.github.steve_linux.photograin.model.LightroomSkipped
import io.github.steve_linux.photograin.model.MiniXml
import io.github.steve_linux.photograin.model.XmpSidecar
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertThrows
import org.junit.Assert.assertTrue
import org.junit.Test

class LightroomPresetTest {
    /** A preset written as Lightroom Classic writes them: values as attributes, lists as elements. */
    private val xmp = """
        <x:xmpmeta xmlns:x="adobe:ns:meta/" x:xmptk="Adobe XMP Core 7.0-c000">
         <rdf:RDF xmlns:rdf="http://www.w3.org/1999/02/22-rdf-syntax-ns#">
          <rdf:Description rdf:about=""
            xmlns:crs="http://ns.adobe.com/camera-raw-settings/1.0/"
            crs:PresetType="Normal"
            crs:Version="15.0"
            crs:ProcessVersion="11.0"
            crs:Exposure2012="+0.50"
            crs:Contrast2012="+20"
            crs:Highlights2012="-40"
            crs:Shadows2012="+30"
            crs:Whites2012="0"
            crs:Blacks2012="-10"
            crs:Texture="+10"
            crs:Clarity2012="+15"
            crs:Dehaze="+5"
            crs:Vibrance="+25"
            crs:Saturation="-10"
            crs:IncrementalTemperature="+12"
            crs:IncrementalTint="-6"
            crs:HueAdjustmentOrange="-8"
            crs:SaturationAdjustmentBlue="-30"
            crs:LuminanceAdjustmentGreen="+20"
            crs:SplitToningShadowHue="200"
            crs:SplitToningShadowSaturation="20"
            crs:SplitToningHighlightHue="40"
            crs:SplitToningHighlightSaturation="15"
            crs:SplitToningBalance="-20"
            crs:ColorGradeMidtoneHue="30"
            crs:ColorGradeMidtoneSat="5"
            crs:ColorGradeShadowLum="-10"
            crs:ColorGradeBlending="50"
            crs:ParametricShadows="+10"
            crs:ParametricHighlights="-15"
            crs:ParametricShadowSplit="25"
            crs:PostCropVignetteAmount="-20"
            crs:PostCropVignetteMidpoint="40"
            crs:PostCropVignetteFeather="60"
            crs:PostCropVignetteRoundness="0"
            crs:GrainAmount="25"
            crs:GrainSize="30"
            crs:GrainFrequency="60"
            crs:SharpenDetail="25"
            crs:ToneCurveName2012="Custom"
            crs:HasSettings="True">
           <crs:Name>
            <rdf:Alt>
             <rdf:li xml:lang="x-default">Film &amp; Sole</rdf:li>
            </rdf:Alt>
           </crs:Name>
           <crs:ToneCurvePV2012>
            <rdf:Seq>
             <rdf:li>0, 20</rdf:li>
             <rdf:li>128, 128</rdf:li>
             <rdf:li>255, 240</rdf:li>
            </rdf:Seq>
           </crs:ToneCurvePV2012>
           <crs:ToneCurvePV2012Red>
            <rdf:Seq>
             <rdf:li>0, 0</rdf:li>
             <rdf:li>255, 255</rdf:li>
            </rdf:Seq>
           </crs:ToneCurvePV2012Red>
          </rdf:Description>
         </rdf:RDF>
        </x:xmpmeta>
    """.trimIndent()

    @Test
    fun readsAnXmpPresetAndConvertsItsSliders() {
        val result = LightroomPreset.import(xmp)
        assertEquals("Film & Sole", result.name)
        val a = result.adjustments
        assertEquals(0.5f, a.exposure, 1e-6f)
        assertEquals(0.2f, a.contrast, 1e-6f)
        assertEquals(-0.4f, a.highlights, 1e-6f)
        assertEquals(0.3f, a.shadows, 1e-6f)
        assertEquals(0f, a.whites, 1e-6f)
        assertEquals(-0.1f, a.blacks, 1e-6f)
        assertEquals(0.1f, a.texture, 1e-6f)
        assertEquals(0.15f, a.clarity, 1e-6f)
        assertEquals(0.05f, a.dehaze, 1e-6f)
        assertEquals(0.25f, a.vibrance, 1e-6f)
        assertEquals(-0.1f, a.saturation, 1e-6f)
        assertEquals(0.12f, a.temperature, 1e-6f)
        assertEquals(-0.06f, a.tint, 1e-6f)
        assertEquals(-0.08f, a.hsl.hue[HslBand.ORANGE.ordinal], 1e-6f)
        assertEquals(-0.3f, a.hsl.saturation[HslBand.BLUE.ordinal], 1e-6f)
        assertEquals(0.2f, a.hsl.luminance[HslBand.GREEN.ordinal], 1e-6f)
        assertEquals(200f, a.colorGrade.shadows.hue, 1e-6f)
        assertEquals(0.2f, a.colorGrade.shadows.intensity, 1e-6f)
        assertEquals(-0.1f, a.colorGrade.shadows.luminance, 1e-6f)
        assertEquals(40f, a.colorGrade.highlights.hue, 1e-6f)
        assertEquals(0.15f, a.colorGrade.highlights.intensity, 1e-6f)
        assertEquals(30f, a.colorGrade.midtones.hue, 1e-6f)
        assertEquals(-0.2f, a.colorGrade.balance, 1e-6f)
        assertEquals(0.1f, a.curves.parametric.shadows, 1e-6f)
        assertEquals(-0.15f, a.curves.parametric.highlights, 1e-6f)
        assertEquals(-0.2f, a.vignette, 1e-6f)
        assertEquals(0.4f, a.vignetteMidpoint, 1e-6f)
        assertEquals(0.6f, a.vignetteFeather, 1e-6f)
        assertEquals(0f, a.vignetteRoundness, 1e-6f)
        assertEquals(0.25f, a.grain, 1e-6f)
        assertEquals(0.3f, a.grainSize, 1e-6f)
        assertEquals(0.6f, a.grainRoughness, 1e-6f)
        // The master curve is read point by point; an identity channel stays identity.
        val master = a.curves[CurveChannel.MASTER].points
        assertEquals(3, master.size)
        assertEquals(20f / 255f, master[0].y, 1e-6f)
        assertEquals(240f / 255f, master[2].y, 1e-6f)
        assertTrue(a.curves[CurveChannel.RED].isIdentity)
        assertFalse(a.monochrome.enabled)
        // Bookkeeping and sub-sliders without a counterpart are not reported as lost.
        assertEquals(emptySet<LightroomSkipped>(), result.skipped)
        assertTrue(result.converted > 20)
    }

    @Test
    fun presetKeepsThePhotosOwnDetailAndUsesTheFileNameWhenUnnamed() {
        val unnamed = xmp.replace(Regex("<crs:Name>.*?</crs:Name>", RegexOption.DOT_MATCHES_ALL), "")
        val preset = LightroomPreset.import(unnamed).toPreset("from-file")
        assertEquals("from-file", preset.name)
        assertTrue(preset.global)
        assertEquals(0.5f, preset.adjustments.exposure, 1e-6f)
    }

    @Test
    fun masksAreLeftOutAndTheirLocalValuesDoNotBecomeGlobal() {
        val withMask = """
            <x:xmpmeta xmlns:x="adobe:ns:meta/">
             <rdf:RDF xmlns:rdf="http://www.w3.org/1999/02/22-rdf-syntax-ns#">
              <rdf:Description rdf:about="" xmlns:crs="http://ns.adobe.com/camera-raw-settings/1.0/"
                crs:Exposure2012="-0.30" crs:CameraProfile="Adobe Monochrome" crs:WhiteBalance="Custom"
                crs:Temperature="5200" crs:Tint="+8" crs:LensProfileEnable="1" crs:PerspectiveUpright="2">
               <crs:MaskGroupBasedCorrections>
                <rdf:Seq>
                 <rdf:li>
                  <rdf:Description crs:What="Correction" crs:LocalExposure2012="+1.5" crs:Exposure2012="+2"/>
                 </rdf:li>
                </rdf:Seq>
               </crs:MaskGroupBasedCorrections>
              </rdf:Description>
             </rdf:RDF>
            </x:xmpmeta>
        """.trimIndent()
        val result = LightroomPreset.import(withMask)
        assertEquals(-0.3f, result.adjustments.exposure, 1e-6f)
        assertEquals(0f, result.adjustments.temperature, 1e-6f)
        assertEquals(
            setOf(LightroomSkipped.MASKS, LightroomSkipped.PROFILE, LightroomSkipped.WHITE_BALANCE, LightroomSkipped.LENS_AND_GEOMETRY),
            result.skipped,
        )
    }

    @Test
    fun readsValuesWrittenAsElementsAndBlackAndWhite() {
        val text = """
            <x:xmpmeta xmlns:x="adobe:ns:meta/"><rdf:RDF xmlns:rdf="http://www.w3.org/1999/02/22-rdf-syntax-ns#">
             <rdf:Description xmlns:crs="http://ns.adobe.com/camera-raw-settings/1.0/">
              <crs:Exposure2012>1.25</crs:Exposure2012>
              <crs:ConvertToGrayscale>True</crs:ConvertToGrayscale>
              <crs:GrayMixerRed>+40</crs:GrayMixerRed>
              <crs:GrayMixerBlue>-60</crs:GrayMixerBlue>
              <crs:Look><rdf:Description crs:Name="Adobe Color" crs:Amount="1"/></crs:Look>
             </rdf:Description>
            </rdf:RDF></x:xmpmeta>
        """.trimIndent()
        val result = LightroomPreset.import(text)
        val a = result.adjustments
        assertEquals(1.25f, a.exposure, 1e-6f)
        assertTrue(a.monochrome.enabled)
        assertEquals(0.4f, a.monochrome[HslBand.RED], 1e-6f)
        assertEquals(-0.6f, a.monochrome[HslBand.BLUE], 1e-6f)
        // The default color profile is not a loss.
        assertEquals(emptySet<LightroomSkipped>(), result.skipped)
        assertNull(result.name)
    }

    @Test
    fun valuesBeyondPhotograinsRangesAreClamped() {
        val text = """<rdf:RDF xmlns:rdf="http://www.w3.org/1999/02/22-rdf-syntax-ns#"
            xmlns:crs="http://ns.adobe.com/camera-raw-settings/1.0/">
            <rdf:Description crs:Exposure2012="+5.00" crs:Sharpness="150" crs:Saturation="-100"/></rdf:RDF>"""
        val a = LightroomPreset.import(text).adjustments
        assertEquals(4f, a.exposure, 1e-6f)
        assertEquals(1f, a.sharpness, 1e-6f)
        assertEquals(-1f, a.saturation, 1e-6f)
    }

    @Test
    fun readsAnLrTemplate() {
        val template = """
            s = {
                id = "7A1B2C3D-0000-4000-8000-000000000000",
                internalName = "Warm Fade",
                title = ZSTR "$$$/Templates/Warm=Warm Fade",
                type = "Develop",
                value = {
                    settings = {
                        Exposure2012 = 0.35,
                        Contrast2012 = -15,
                        Shadows2012 = 25,
                        ConvertToGrayscale = false,
                        IncrementalTemperature = 18,
                        HueAdjustmentAqua = -12,
                        ToneCurvePV2012 = {
                            0,
                            30,
                            255,
                            235,
                        },
                        -- a comment
                        ProcessVersion = "11.0",
                    },
                    uuid = "7A1B2C3D-0000-4000-8000-000000000000",
                },
                version = 0,
            }
        """.trimIndent()
        val result = LightroomPreset.import(template)
        assertEquals("Warm Fade", result.name)
        val a = result.adjustments
        assertEquals(0.35f, a.exposure, 1e-6f)
        assertEquals(-0.15f, a.contrast, 1e-6f)
        assertEquals(0.25f, a.shadows, 1e-6f)
        assertEquals(0.18f, a.temperature, 1e-6f)
        assertEquals(-0.12f, a.hsl.hue[HslBand.AQUA.ordinal], 1e-6f)
        assertFalse(a.monochrome.enabled)
        val curve = a.curves.master.points
        assertEquals(30f / 255f, curve.first().y, 1e-6f)
        assertEquals(235f / 255f, curve.last().y, 1e-6f)
    }

    @Test
    fun legacyNamesOnlyWhenTheModernOnesAreMissing() {
        val old = """<rdf:RDF xmlns:rdf="http://www.w3.org/1999/02/22-rdf-syntax-ns#"
            xmlns:crs="http://ns.adobe.com/camera-raw-settings/1.0/">
            <rdf:Description crs:Exposure="+1.00" crs:Recovery="50" crs:FillLight="20" crs:Contrast="25"/></rdf:RDF>"""
        val a = LightroomPreset.import(old).adjustments
        assertEquals(1f, a.exposure, 1e-6f)
        assertEquals(-0.5f, a.highlights, 1e-6f)
        assertEquals(0.2f, a.shadows, 1e-6f)
        assertEquals(0f, a.contrast, 1e-6f)
        val both = old.replace("crs:Exposure=", "crs:Exposure2012=\"0\" crs:Exposure=")
        assertEquals(0f, LightroomPreset.import(both).adjustments.exposure, 1e-6f)
    }

    @Test
    fun refusesWhatIsNotAPreset() {
        assertThrows(IllegalArgumentException::class.java) { LightroomPreset.import("<html><body>hi</body></html>") }
        assertThrows(IllegalArgumentException::class.java) { LightroomPreset.import("just text") }
        assertThrows(IllegalArgumentException::class.java) { LightroomPreset.import("<a><b></a>") }
    }

    @Test
    fun refusesDocumentTypesSoNoEntityCanExpand() {
        val bomb = """<?xml version="1.0"?><!DOCTYPE lol [<!ENTITY lol "lol">]><x:xmpmeta xmlns:x="adobe:ns:meta/">&lol;</x:xmpmeta>"""
        assertThrows(IllegalArgumentException::class.java) { MiniXml.parse(bomb) }
    }

    @Test
    fun xmlReaderResolvesNamespacesEntitiesAndCdata() {
        val root = MiniXml.parse(
            """<?xml version="1.0"?><!-- c --><a xmlns="urn:d" xmlns:p="urn:p" p:k='1 &lt; 2'><p:b>x&#233;<![CDATA[<y>]]></p:b><c/></a>""",
        )
        assertEquals("urn:d", root.namespace)
        assertEquals("1 < 2", root.attribute("urn:p", "k"))
        assertEquals("xé<y>", root.child("urn:p", "b")?.text)
        assertEquals("urn:d", root.child("urn:d", "c")?.namespace)
    }

    @Test
    fun sidecarRoundTripsRatingKeywordsAndRejection() {
        val sidecar = XmpSidecar(rating = 4, keywords = listOf("mare", "Tramonto <rosso>", "Ca' d'Oro"))
        assertEquals(sidecar, XmpSidecar.read(sidecar.write()))
        val rejected = XmpSidecar(rejected = true)
        assertEquals(rejected, XmpSidecar.read(rejected.write()))
        assertEquals(XmpSidecar(), XmpSidecar.read(XmpSidecar().write()))
    }

    @Test
    fun sidecarReadsLightroomsHierarchicalKeywordsAndElementRating() {
        val text = """
            <x:xmpmeta xmlns:x="adobe:ns:meta/"><rdf:RDF xmlns:rdf="http://www.w3.org/1999/02/22-rdf-syntax-ns#">
             <rdf:Description rdf:about="" xmlns:xmp="http://ns.adobe.com/xap/1.0/"
               xmlns:dc="http://purl.org/dc/elements/1.1/" xmlns:lr="http://ns.adobe.com/lightroom/1.0/">
              <xmp:Rating>3</xmp:Rating>
              <dc:subject><rdf:Bag><rdf:li>Venezia</rdf:li><rdf:li>gondola</rdf:li></rdf:Bag></dc:subject>
              <lr:hierarchicalSubject><rdf:Bag><rdf:li>Luoghi|Italia|Venezia</rdf:li><rdf:li>Eventi|Carnevale</rdf:li></rdf:Bag></lr:hierarchicalSubject>
             </rdf:Description>
            </rdf:RDF></x:xmpmeta>
        """.trimIndent()
        val sidecar = XmpSidecar.read(text)
        assertEquals(3, sidecar.rating)
        assertFalse(sidecar.rejected)
        assertEquals(listOf("Venezia", "gondola", "Carnevale"), sidecar.keywords)
    }
}
