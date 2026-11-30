package com.example.androidappbuild

import android.graphics.Bitmap
import android.graphics.Color
import androidx.test.ext.junit.runners.AndroidJUnit4
import com.example.androidappbuild.logo.HttpFetcher
import com.example.androidappbuild.logo.LogoFetchResult
import com.example.androidappbuild.logo.RemoteCarrierLogoFetcher
import com.example.androidappbuild.logo.UrlConnectionHttpFetcher
import com.example.androidappbuild.network.CarrierIdentity
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertThrows
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.annotation.Config
import org.robolectric.annotation.GraphicsMode
import java.io.ByteArrayOutputStream
import java.io.IOException
import java.io.InputStream
import java.net.HttpURLConnection
import java.net.SocketTimeoutException

/**
 * Tests the strict square-only 4-tier carrier logo discovery waterfall:
 * Wikidata P8972/square P154 emblems, iTunes Search API 512x512 carrier app icons,
 * Commons square-icon search fallback, decoded aspect-ratio enforcement, and IO resilience.
 */
@RunWith(AndroidJUnit4::class)
@Config(sdk = [37])
@GraphicsMode(GraphicsMode.Mode.NATIVE)
class RemoteCarrierLogoFetcherTest {
    @Test
    fun `validates source dimensions before decoding and samples large accepted artwork`() {
        val fetcher = RemoteCarrierLogoFetcher(HttpFetcher { null })
        assertNull(fetcher.logoSampleSize(5_000, 5_000))
        assertNull(fetcher.logoSampleSize(1_200, 200))
        assertNull(fetcher.logoSampleSize(-1, -1))
        assertEquals(4, fetcher.logoSampleSize(1_440, 1_440))

        val bitmap = requireNotNull(
            fetcher.decodeSquareBitmap(encodeTestPng(1_440, 1_440, Color.RED)),
        )
        try {
            assertEquals(360, bitmap.width)
            assertEquals(360, bitmap.height)
            assertEquals(Color.RED, bitmap.getPixel(100, 100))
        } finally {
            bitmap.recycle()
        }
    }

    @Test
    fun `transport rejects a response that finishes reading after the shared request deadline`() {
        var elapsed = 0L
        var disconnected = false
        val transport = UrlConnectionHttpFetcher(
            openConnection = { url ->
                object : HttpURLConnection(url) {
                    override fun connect() = Unit
                    override fun usingProxy() = false
                    override fun disconnect() { disconnected = true }
                    override fun getResponseCode() = HTTP_OK
                    override fun getInputStream(): InputStream = object : InputStream() {
                        override fun read(): Int {
                            elapsed += UrlConnectionHttpFetcher.LOOKUP_BUDGET_MS
                            return -1
                        }
                    }
                }
            },
            elapsedRealtime = { elapsed },
        )

        assertThrows(SocketTimeoutException::class.java) { transport.getBytes("https://example.test/logo") }
        assertTrue(disconnected)
    }

    @Test
    fun `fetches T-Mobile logo from Wikidata P154 and Commons Special FilePath`() {
        val requestedUrls = mutableListOf<String>()
        val pngBytes = encodeTestPng(width = 96, height = 80, color = 0xFFE20074.toInt())
        val expectedImageUrl =
            "https://commons.wikimedia.org/wiki/Special:FilePath/T-Mobile_US_Logo.png?width=360"

        val fetcher = RemoteCarrierLogoFetcher(
            HttpFetcher { url ->
                requestedUrls.add(url)
                when {
                    url.contains("action=wbsearchentities") && url.contains("search=T-Mobile") ->
                        """
                        {
                          "search": [
                            {
                              "id": "Q327634",
                              "label": "T-Mobile US",
                              "description": "wireless network operator in the United States"
                            }
                          ]
                        }
                        """.trimIndent().toByteArray(Charsets.UTF_8)

                    url.contains("action=wbgetentities") && url.contains("ids=Q327634") ->
                        """
                        {
                          "entities": {
                            "Q327634": {
                              "claims": {
                                "P154": [
                                  {
                                    "rank": "normal",
                                    "mainsnak": {
                                      "datavalue": {
                                        "value": "T-Mobile US Logo.png",
                                        "type": "string"
                                      }
                                    }
                                  }
                                ]
                              }
                            }
                          }
                        }
                        """.trimIndent().toByteArray(Charsets.UTF_8)

                    url.contains("prop=imageinfo") && url.contains("T-Mobile+US+Logo.png") ->
                        """
                        {
                          "query": {
                            "pages": {
                              "1001": {
                                "title": "File:T-Mobile US Logo.png",
                                "imageinfo": [
                                  {
                                    "width": 96,
                                    "height": 80
                                  }
                                ]
                              }
                            }
                          }
                        }
                        """.trimIndent().toByteArray(Charsets.UTF_8)

                    url == expectedImageUrl -> pngBytes
                    else -> null
                }
            },
        )

        val result = fetcher.fetchLogo(CarrierIdentity(displayName = "T-Mobile", countryIso = "us"))
        assertTrue(result is LogoFetchResult.Success)
        val success = result as LogoFetchResult.Success
        assertEquals(expectedImageUrl, success.sourceUrl)
        assertEquals(96, success.bitmap.width)
        assertEquals(80, success.bitmap.height)
        assertEquals(4, requestedUrls.size)
        assertTrue(requestedUrls[0].contains("wbsearchentities"))
        assertTrue(requestedUrls[1].contains("wbgetentities"))
        assertTrue(requestedUrls[2].contains("prop=imageinfo"))
        assertEquals(expectedImageUrl, requestedUrls[3])
    }

    @Test
    fun `disambiguates Orange telecom entity over higher-ranked citrus fruit`() {
        val requestedUrls = mutableListOf<String>()
        val pngBytes = encodeTestPng(width = 80, height = 80, color = 0xFFFF7900.toInt())
        val expectedImageUrl =
            "https://commons.wikimedia.org/wiki/Special:FilePath/Orange_logo.svg?width=360"

        val fetcher = RemoteCarrierLogoFetcher(
            HttpFetcher { url ->
                requestedUrls.add(url)
                when {
                    url.contains("action=wbsearchentities") && url.contains("search=Orange") ->
                        """
                        {
                          "search": [
                            {
                              "id": "Q13191",
                              "label": "Orange",
                              "description": "fruit of the citrus species"
                            },
                            {
                              "id": "Q1431486",
                              "label": "Orange",
                              "description": "French multinational telecommunications corporation"
                            }
                          ]
                        }
                        """.trimIndent().toByteArray(Charsets.UTF_8)

                    url.contains("Q13191") ->
                        throw AssertionError("Must not fetch claims for citrus fruit Q13191")

                    url.contains("action=wbgetentities") && url.contains("ids=Q1431486") ->
                        """
                        {
                          "entities": {
                            "Q1431486": {
                              "claims": {
                                "P154": [
                                  {
                                    "mainsnak": {
                                      "datavalue": {
                                        "value": "Orange logo.svg",
                                        "type": "string"
                                      }
                                    }
                                  }
                                ]
                              }
                            }
                          }
                        }
                        """.trimIndent().toByteArray(Charsets.UTF_8)

                    url.contains("prop=imageinfo") && url.contains("Orange+logo.svg") ->
                        """
                        {
                          "query": {
                            "pages": {
                              "1002": {
                                "title": "File:Orange logo.svg",
                                "imageinfo": [
                                  {
                                    "width": 80,
                                    "height": 80
                                  }
                                ]
                              }
                            }
                          }
                        }
                        """.trimIndent().toByteArray(Charsets.UTF_8)

                    url == expectedImageUrl -> pngBytes
                    else -> null
                }
            },
        )

        val result = fetcher.fetchLogo(CarrierIdentity(displayName = "Orange", countryIso = "fr"))
        assertTrue(result is LogoFetchResult.Success)
        val success = result as LogoFetchResult.Success
        assertEquals(expectedImageUrl, success.sourceUrl)
        assertEquals(80, success.bitmap.width)
        assertFalse(requestedUrls.any { it.contains("Q13191") })
    }

    @Test
    fun `falls back to mobile query when initial search yields only non-telecom number`() {
        val requestedUrls = mutableListOf<String>()
        val pngBytes = encodeTestPng(width = 72, height = 72, color = Color.BLACK)
        val expectedImageUrl =
            "https://commons.wikimedia.org/wiki/Special:FilePath/Three_UK_logo.png?width=360"

        val fetcher = RemoteCarrierLogoFetcher(
            HttpFetcher { url ->
                requestedUrls.add(url)
                when {
                    url.contains("search=Three&") ->
                        """
                        {
                          "search": [
                            {
                              "id": "Q201",
                              "label": "3",
                              "description": "natural number"
                            }
                          ]
                        }
                        """.trimIndent().toByteArray(Charsets.UTF_8)

                    url.contains("search=Three+mobile&") ->
                        """
                        {
                          "search": [
                            {
                              "id": "Q407009",
                              "label": "Three UK",
                              "description": "British telecommunications and internet service provider"
                            }
                          ]
                        }
                        """.trimIndent().toByteArray(Charsets.UTF_8)

                    url.contains("Q201") ->
                        throw AssertionError("Must not fetch claims for number Q201")

                    url.contains("action=wbgetentities") && url.contains("ids=Q407009") ->
                        """
                        {
                          "entities": {
                            "Q407009": {
                              "claims": {
                                "P154": [
                                  {
                                    "mainsnak": {
                                      "datavalue": {
                                        "value": "Three UK logo.png",
                                        "type": "string"
                                      }
                                    }
                                  }
                                ]
                              }
                            }
                          }
                        }
                        """.trimIndent().toByteArray(Charsets.UTF_8)

                    url.contains("prop=imageinfo") && url.contains("Three+UK+logo.png") ->
                        """
                        {
                          "query": {
                            "pages": {
                              "1003": {
                                "title": "File:Three UK logo.png",
                                "imageinfo": [
                                  {
                                    "width": 72,
                                    "height": 72
                                  }
                                ]
                              }
                            }
                          }
                        }
                        """.trimIndent().toByteArray(Charsets.UTF_8)

                    url == expectedImageUrl -> pngBytes
                    else -> null
                }
            },
        )

        val result = fetcher.fetchLogo(CarrierIdentity(displayName = "Three", countryIso = "gb"))
        assertTrue(result is LogoFetchResult.Success)
        assertEquals(expectedImageUrl, (result as LogoFetchResult.Success).sourceUrl)
        assertTrue(requestedUrls.any { it.contains("search=Three&") })
        assertTrue(requestedUrls.any { it.contains("search=Three+mobile&") })
    }

    @Test
    fun `prefers candidate matching carrier countryIso when multiple telecom entities exist`() {
        val requestedClaims = mutableListOf<String>()
        val pngBytes = encodeTestPng(width = 64, height = 64, color = 0xFFE20074.toInt())
        val expectedUrl =
            "https://commons.wikimedia.org/wiki/Special:FilePath/Deutsche_Telekom_logo.png?width=360"

        val fetcher = RemoteCarrierLogoFetcher(
            HttpFetcher { url ->
                when {
                    url.contains("action=wbsearchentities") ->
                        """
                        {
                          "search": [
                            {
                              "id": "Q111",
                              "label": "Telekom Austria",
                              "description": "Austrian telecommunications company"
                            },
                            {
                              "id": "Q222",
                              "label": "Deutsche Telekom",
                              "description": "German telecommunications company"
                            }
                          ]
                        }
                        """.trimIndent().toByteArray(Charsets.UTF_8)

                    url.contains("action=wbgetentities") -> {
                        requestedClaims.add(url)
                        if (url.contains("ids=Q222")) {
                            """
                            {
                              "entities": {
                                "Q222": {
                                  "claims": {
                                    "P154": [
                                      {"mainsnak": {"datavalue": {"value": "Deutsche Telekom logo.png"}}}
                                    ]
                                  }
                                }
                              }
                            }
                            """.trimIndent().toByteArray(Charsets.UTF_8)
                        } else {
                            """{"entities": {}}""".toByteArray(Charsets.UTF_8)
                        }
                    }

                    url.contains("prop=imageinfo") ->
                        """
                        {
                          "query": {
                            "pages": {
                              "1004": {
                                "title": "File:Deutsche Telekom logo.png",
                                "imageinfo": [
                                  {
                                    "width": 64,
                                    "height": 64
                                  }
                                ]
                              }
                            }
                          }
                        }
                        """.trimIndent().toByteArray(Charsets.UTF_8)

                    url == expectedUrl -> pngBytes
                    else -> null
                }
            },
        )

        val result = fetcher.fetchLogo(CarrierIdentity(displayName = "Telekom", countryIso = "de"))
        assertTrue(result is LogoFetchResult.Success)
        assertEquals(expectedUrl, (result as LogoFetchResult.Success).sourceUrl)
        assertEquals(1, requestedClaims.size)
        assertTrue(requestedClaims[0].contains("ids=Q222"))
    }

    @Test
    fun `selects square P8972 icon over wide P154 wordmark and skips deprecated claims`() {
        val requestedUrls = mutableListOf<String>()
        val iconBytes = encodeTestPng(width = 128, height = 128, color = 0xFFE20074.toInt())
        val expectedIconThumbUrl = "https://upload.wikimedia.org/wikipedia/commons/thumb/360px-T-Mobile_icon.png"
        val wordmarkThumbUrl = "https://upload.wikimedia.org/wikipedia/commons/thumb/360px-T-Mobile_wordmark.png"
        val deprecatedUrl = "https://upload.wikimedia.org/wikipedia/commons/thumb/360px-T-Mobile_deprecated.png"

        val fetcher = RemoteCarrierLogoFetcher(
            HttpFetcher { url ->
                requestedUrls.add(url)
                when {
                    url.contains("action=wbsearchentities") ->
                        """
                        {
                          "search": [
                            {
                              "id": "Q327634",
                              "label": "T-Mobile US",
                              "description": "wireless network operator in the United States"
                            }
                          ]
                        }
                        """.trimIndent().toByteArray(Charsets.UTF_8)

                    url.contains("action=wbgetentities") && url.contains("ids=Q327634") ->
                        """
                        {
                          "entities": {
                            "Q327634": {
                              "claims": {
                                "P154": [
                                  {
                                    "rank": "preferred",
                                    "mainsnak": {
                                      "datavalue": {
                                        "value": "T-Mobile_wordmark.svg",
                                        "type": "string"
                                      }
                                    }
                                  }
                                ],
                                "P8972": [
                                  {
                                    "rank": "deprecated",
                                    "mainsnak": {
                                      "datavalue": {
                                        "value": "T-Mobile_deprecated.svg",
                                        "type": "string"
                                      }
                                    }
                                  },
                                  {
                                    "rank": "normal",
                                    "mainsnak": {
                                      "datavalue": {
                                        "value": "T-Mobile_icon.svg",
                                        "type": "string"
                                      }
                                    }
                                  }
                                ]
                              }
                            }
                          }
                        }
                        """.trimIndent().toByteArray(Charsets.UTF_8)

                    url.contains("prop=imageinfo") ->
                        """
                        {
                          "query": {
                            "normalized": [
                              {"from": "File:T-Mobile_wordmark.svg", "to": "File:T-Mobile wordmark.svg"},
                              {"from": "File:T-Mobile_icon.svg", "to": "File:T-Mobile icon.svg"}
                            ],
                            "pages": {
                              "201": {
                                "title": "File:T-Mobile wordmark.svg",
                                "imageinfo": [
                                  {
                                    "width": 800,
                                    "height": 200,
                                    "thumburl": "$wordmarkThumbUrl",
                                    "url": "https://upload.wikimedia.org/wikipedia/commons/T-Mobile_wordmark.svg"
                                  }
                                ]
                              },
                              "202": {
                                "title": "File:T-Mobile icon.svg",
                                "imageinfo": [
                                  {
                                    "width": 512,
                                    "height": 512,
                                    "thumburl": "$expectedIconThumbUrl",
                                    "url": "https://upload.wikimedia.org/wikipedia/commons/T-Mobile_icon.svg"
                                  }
                                ]
                              }
                            }
                          }
                        }
                        """.trimIndent().toByteArray(Charsets.UTF_8)

                    url == expectedIconThumbUrl -> iconBytes
                    url == deprecatedUrl -> throw AssertionError("Must skip deprecated P8972 claim")
                    else -> null
                }
            },
        )

        val result = fetcher.fetchLogo(CarrierIdentity(displayName = "T-Mobile", countryIso = "us"))
        assertTrue(result is LogoFetchResult.Success)
        val success = result as LogoFetchResult.Success
        assertEquals(expectedIconThumbUrl, success.sourceUrl)
        assertFalse(requestedUrls.contains(wordmarkThumbUrl))
        assertFalse(requestedUrls.any { it.contains("itunes.apple.com") })
        assertFalse(requestedUrls.any { it.contains("list=search") })
        assertFalse(requestedUrls.any { it.contains("T-Mobile_deprecated.svg") })
    }

    @Test
    fun `selects near-square P154 logo over wide P154 wordmark`() {
        val requestedUrls = mutableListOf<String>()
        val nearSquareBytes = encodeTestPng(width = 120, height = 114, color = 0xFFCD040B.toInt())
        val wordmarkUrl = "https://upload.wikimedia.org/wikipedia/commons/thumb/360px-Verizon_wordmark.png"
        val nearSquareUrl = "https://upload.wikimedia.org/wikipedia/commons/thumb/360px-Verizon_check_2024.png"

        val fetcher = RemoteCarrierLogoFetcher(
            HttpFetcher { url ->
                requestedUrls.add(url)
                when {
                    url.contains("action=wbsearchentities") ->
                        """
                        {
                          "search": [
                            {
                              "id": "Q467752",
                              "label": "Verizon",
                              "description": "American telecommunications company"
                            }
                          ]
                        }
                        """.trimIndent().toByteArray(Charsets.UTF_8)

                    url.contains("action=wbgetentities") && url.contains("ids=Q467752") ->
                        """
                        {
                          "entities": {
                            "Q467752": {
                              "claims": {
                                "P154": [
                                  {
                                    "rank": "preferred",
                                    "mainsnak": {
                                      "datavalue": {
                                        "value": "Verizon_wordmark.svg",
                                        "type": "string"
                                      }
                                    }
                                  },
                                  {
                                    "rank": "normal",
                                    "mainsnak": {
                                      "datavalue": {
                                        "value": "Verizon_check_2024.png",
                                        "type": "string"
                                      }
                                    }
                                  }
                                ]
                              }
                            }
                          }
                        }
                        """.trimIndent().toByteArray(Charsets.UTF_8)

                    url.contains("prop=imageinfo") ->
                        """
                        {
                          "query": {
                            "pages": {
                              "301": {
                                "title": "File:Verizon_wordmark.svg",
                                "imageinfo": [
                                  {
                                    "width": 1000,
                                    "height": 250,
                                    "thumburl": "$wordmarkUrl"
                                  }
                                ]
                              },
                              "302": {
                                "title": "File:Verizon_check_2024.png",
                                "imageinfo": [
                                  {
                                    "width": 400,
                                    "height": 380,
                                    "thumburl": "$nearSquareUrl"
                                  }
                                ]
                              }
                            }
                          }
                        }
                        """.trimIndent().toByteArray(Charsets.UTF_8)

                    url == nearSquareUrl -> nearSquareBytes
                    else -> null
                }
            },
        )

        val result = fetcher.fetchLogo(CarrierIdentity(displayName = "Verizon", countryIso = "us"))
        assertTrue(result is LogoFetchResult.Success)
        assertEquals(nearSquareUrl, (result as LogoFetchResult.Success).sourceUrl)
        assertFalse(requestedUrls.contains(wordmarkUrl))
        assertFalse(requestedUrls.any { it.contains("itunes.apple.com") })
        assertFalse(requestedUrls.any { it.contains("list=search") })
    }

    @Test
    fun `falls back to iTunes 512x512 carrier app icon when Wikidata only has wide P154 wordmark`() {
        val requestedUrls = mutableListOf<String>()
        val accountBytes = encodeTestPng(width = 512, height = 512, color = 0xFFE20074.toInt())
        val wordmarkThumbUrl = "https://upload.wikimedia.org/wikipedia/commons/thumb/360px-T-Mobile_wordmark.png"
        val accountIconUrl = "https://is1-ssl.mzstatic.com/image/thumb/CarrierAccount/512x512bb.jpg"
        val prepaidIconUrl = "https://is1-ssl.mzstatic.com/image/thumb/Prepaid/512x512bb.jpg"
        val unrelatedIconUrl = "https://is1-ssl.mzstatic.com/image/thumb/Unrelated/512x512bb.jpg"

        val fetcher = RemoteCarrierLogoFetcher(
            HttpFetcher { url ->
                requestedUrls.add(url)
                when {
                    url.contains("action=wbsearchentities") ->
                        """
                        {
                          "search": [
                            {
                              "id": "Q327634",
                              "label": "T-Mobile US",
                              "description": "wireless network operator in the United States"
                            }
                          ]
                        }
                        """.trimIndent().toByteArray(Charsets.UTF_8)

                    url.contains("action=wbgetentities") && url.contains("ids=Q327634") ->
                        """
                        {
                          "entities": {
                            "Q327634": {
                              "claims": {
                                "P154": [
                                  {
                                    "rank": "preferred",
                                    "mainsnak": {
                                      "datavalue": {
                                        "value": "T-Mobile_wordmark.svg",
                                        "type": "string"
                                      }
                                    }
                                  }
                                ]
                              }
                            }
                          }
                        }
                        """.trimIndent().toByteArray(Charsets.UTF_8)

                    url.contains("prop=imageinfo") && url.contains("T-Mobile_wordmark.svg") ->
                        """
                        {
                          "query": {
                            "pages": {
                              "201": {
                                "title": "File:T-Mobile_wordmark.svg",
                                "imageinfo": [
                                  {
                                    "width": 1000,
                                    "height": 200,
                                    "thumburl": "$wordmarkThumbUrl"
                                  }
                                ]
                              }
                            }
                          }
                        }
                        """.trimIndent().toByteArray(Charsets.UTF_8)

                    url.contains("itunes.apple.com/search") && url.contains("country=us") ->
                        """
                        {
                          "results": [
                            {
                              "trackName": "T-Scan",
                              "sellerName": "Random Corp",
                              "primaryGenreName": "Utilities",
                              "artworkUrl512": "$unrelatedIconUrl"
                            },
                            {
                              "trackName": "T-Mobile Prepaid",
                              "sellerName": "T-Mobile USA, Inc.",
                              "primaryGenreName": "Utilities",
                              "artworkUrl512": "$prepaidIconUrl"
                            },
                            {
                              "trackName": "T Mobile",
                              "sellerName": "T-Mobile USA, Inc.",
                              "primaryGenreName": "Utilities",
                              "artworkUrl512": "$accountIconUrl"
                            }
                          ]
                        }
                        """.trimIndent().toByteArray(Charsets.UTF_8)

                    url == accountIconUrl -> accountBytes
                    else -> null
                }
            },
        )

        val result = fetcher.fetchLogo(CarrierIdentity(displayName = "T-Mobile", countryIso = "us"))
        assertTrue(result is LogoFetchResult.Success)
        val success = result as LogoFetchResult.Success
        assertEquals(accountIconUrl, success.sourceUrl)
        assertEquals(512, success.bitmap.width)
        assertEquals(512, success.bitmap.height)
        assertFalse(requestedUrls.contains(wordmarkThumbUrl))
        assertFalse(requestedUrls.contains(prepaidIconUrl))
        assertFalse(requestedUrls.contains(unrelatedIconUrl))
        assertFalse(requestedUrls.any { it.contains("list=search") })
    }

    @Test
    fun `rejects Mint Mobile for a T-Mobile lookup in every artwork source`() {
        val requests = mutableListOf<String>()
        val mintUrl = "https://is1-ssl.mzstatic.com/image/thumb/Mint/512x512bb.jpg"
        val mintBytes = encodeTestPng(width = 512, height = 512, color = 0xFF50B781.toInt())
        val fetcher = RemoteCarrierLogoFetcher(
            HttpFetcher { url ->
                requests.add(url)
                when {
                    url.contains("action=wbsearchentities") ->
                        """{"search":[{"id":"Q999","label":"Mint Mobile","description":"mobile network operator"}]}"""
                            .toByteArray()
                    url.contains("itunes.apple.com/search") ->
                        """{"results":[{"trackName":"Mint Mobile","sellerName":"UVNV, Inc.","primaryGenreName":"Utilities","artworkUrl512":"$mintUrl"}]}"""
                            .toByteArray()
                    url.contains("list=search") ->
                        """{"query":{"search":[{"title":"File:Mint Mobile logo.svg"}]}}""".toByteArray()
                    url == mintUrl -> mintBytes
                    else -> null
                }
            },
        )

        assertEquals(LogoFetchResult.NotFound, fetcher.fetchLogo(CarrierIdentity("T-Mobile")))
        assertFalse(requests.any { it == mintUrl || it.contains("wbgetentities") || it.contains("prop=imageinfo") })
    }

    @Test
    fun `uses country-scoped iTunes lookup for NTT DOCOMO, rejects unrelated apps, and supports Google Fi trackMatch`() {
        val docomoRequestedUrls = mutableListOf<String>()
        val docomoBytes = encodeTestPng(width = 512, height = 512, color = 0xFFCC0033.toInt())
        val docomoIconUrl = "https://is1-ssl.mzstatic.com/image/thumb/Docomo/512x512bb.jpg"
        val unrelatedJpUrl = "https://is1-ssl.mzstatic.com/image/thumb/WeatherJP/512x512bb.jpg"

        val docomoFetcher = RemoteCarrierLogoFetcher(
            HttpFetcher { url ->
                docomoRequestedUrls.add(url)
                when {
                    url.contains("action=wbsearchentities") ->
                        """{"search": []}""".toByteArray(Charsets.UTF_8)

                    url.contains("itunes.apple.com/search") && url.contains("country=jp") ->
                        """
                        {
                          "results": [
                            {
                              "trackName": "Weather JP",
                              "sellerName": "Weather Co.",
                              "primaryGenreName": "Weather",
                              "artworkUrl512": "$unrelatedJpUrl"
                            },
                            {
                              "trackName": "My docomo",
                              "sellerName": "NTT DOCOMO, INC.",
                              "primaryGenreName": "Utilities",
                              "artworkUrl512": "$docomoIconUrl"
                            }
                          ]
                        }
                        """.trimIndent().toByteArray(Charsets.UTF_8)

                    url == docomoIconUrl -> docomoBytes
                    else -> null
                }
            },
        )

        val docomoResult = docomoFetcher.fetchLogo(CarrierIdentity(displayName = "NTT DOCOMO", countryIso = "jp"))
        assertTrue(docomoResult is LogoFetchResult.Success)
        assertEquals(docomoIconUrl, (docomoResult as LogoFetchResult.Success).sourceUrl)
        assertTrue(docomoRequestedUrls.any { it.contains("itunes.apple.com/search") && it.contains("country=jp") })
        assertFalse(docomoRequestedUrls.contains(unrelatedJpUrl))

        val fiRequestedUrls = mutableListOf<String>()
        val fiBytes = encodeTestPng(width = 512, height = 512, color = 0xFF34A853.toInt())
        val fiIconUrl = "https://is1-ssl.mzstatic.com/image/thumb/GoogleFi/512x512bb.jpg"
        val mapsIconUrl = "https://is1-ssl.mzstatic.com/image/thumb/GoogleMaps/512x512bb.jpg"

        val fiFetcher = RemoteCarrierLogoFetcher(
            HttpFetcher { url ->
                fiRequestedUrls.add(url)
                when {
                    url.contains("action=wbsearchentities") ->
                        """{"search": []}""".toByteArray(Charsets.UTF_8)

                    url.contains("itunes.apple.com/search") && url.contains("country=us") ->
                        """{"results": []}""".toByteArray(Charsets.UTF_8)

                    url.contains("itunes.apple.com/search") && !url.contains("country=") ->
                        """
                        {
                          "results": [
                            {
                              "trackName": "Google Maps",
                              "sellerName": "Google LLC",
                              "primaryGenreName": "Navigation",
                              "artworkUrl512": "$mapsIconUrl"
                            },
                            {
                              "trackName": "Google Fi Wireless",
                              "sellerName": "Google LLC",
                              "primaryGenreName": "Utilities",
                              "artworkUrl512": "$fiIconUrl"
                            }
                          ]
                        }
                        """.trimIndent().toByteArray(Charsets.UTF_8)

                    url == fiIconUrl -> fiBytes
                    else -> null
                }
            },
        )

        val fiResult = fiFetcher.fetchLogo(CarrierIdentity(displayName = "Google Fi", countryIso = "us"))
        assertTrue(fiResult is LogoFetchResult.Success)
        assertEquals(fiIconUrl, (fiResult as LogoFetchResult.Success).sourceUrl)
        assertTrue(fiRequestedUrls.any { it.contains("itunes.apple.com/search") && it.contains("country=us") })
        assertTrue(fiRequestedUrls.any { it.contains("itunes.apple.com/search") && !it.contains("country=") })
        assertFalse(fiRequestedUrls.contains(mapsIconUrl))
    }

    @Test
    fun `falls back to Commons square icon search when Wikidata is wide and iTunes returns empty`() {
        val requestedUrls = mutableListOf<String>()
        val squareIconBytes = encodeTestPng(width = 256, height = 256, color = 0xFF0078D4.toInt())
        val wordmarkThumbUrl = "https://upload.wikimedia.org/wikipedia/commons/thumb/360px-Acme_wordmark.png"
        val squareIconUrl = "https://upload.wikimedia.org/wikipedia/commons/Acme_Wireless_icon.png"

        val fetcher = RemoteCarrierLogoFetcher(
            HttpFetcher { url ->
                requestedUrls.add(url)
                when {
                    url.contains("action=wbsearchentities") ->
                        """
                        {
                          "search": [
                            {
                              "id": "Q777",
                              "label": "Acme Wireless",
                              "description": "mobile network operator"
                            }
                          ]
                        }
                        """.trimIndent().toByteArray(Charsets.UTF_8)

                    url.contains("action=wbgetentities") && url.contains("ids=Q777") ->
                        """
                        {
                          "entities": {
                            "Q777": {
                              "claims": {
                                "P154": [
                                  {
                                    "rank": "preferred",
                                    "mainsnak": {
                                      "datavalue": {
                                        "value": "Acme_Wireless_wordmark.svg",
                                        "type": "string"
                                      }
                                    }
                                  }
                                ]
                              }
                            }
                          }
                        }
                        """.trimIndent().toByteArray(Charsets.UTF_8)

                    url.contains("prop=imageinfo") && url.contains("Acme_Wireless_wordmark.svg") ->
                        """
                        {
                          "query": {
                            "pages": {
                              "401": {
                                "title": "File:Acme_Wireless_wordmark.svg",
                                "imageinfo": [
                                  {
                                    "width": 1000,
                                    "height": 200,
                                    "thumburl": "$wordmarkThumbUrl"
                                  }
                                ]
                              }
                            }
                          }
                        }
                        """.trimIndent().toByteArray(Charsets.UTF_8)

                    url.contains("itunes.apple.com/search") ->
                        """{"results": []}""".toByteArray(Charsets.UTF_8)

                    url.contains("list=search") && url.contains("srnamespace=6") ->
                        """
                        {
                          "query": {
                            "search": [
                              {"title": "File:Unrelated_icon.png"},
                              {"title": "File:Acme_Wireless_wide_banner.png"},
                              {"title": "File:Acme_Wireless_icon.png"}
                            ]
                          }
                        }
                        """.trimIndent().toByteArray(Charsets.UTF_8)

                    url.contains("prop=imageinfo") && url.contains("Acme_Wireless_icon.png") ->
                        """
                        {
                          "query": {
                            "pages": {
                              "402": {
                                "title": "File:Unrelated_icon.png",
                                "imageinfo": [
                                  {
                                    "width": 256,
                                    "height": 256,
                                    "url": "https://upload.wikimedia.org/wikipedia/commons/Unrelated_icon.png"
                                  }
                                ]
                              },
                              "403": {
                                "title": "File:Acme_Wireless_wide_banner.png",
                                "imageinfo": [
                                  {
                                    "width": 900,
                                    "height": 200,
                                    "url": "https://upload.wikimedia.org/wikipedia/commons/Acme_Wireless_wide_banner.png"
                                  }
                                ]
                              },
                              "404": {
                                "title": "File:Acme_Wireless_icon.png",
                                "imageinfo": [
                                  {
                                    "width": 256,
                                    "height": 256,
                                    "url": "$squareIconUrl"
                                  }
                                ]
                              }
                            }
                          }
                        }
                        """.trimIndent().toByteArray(Charsets.UTF_8)

                    url == squareIconUrl -> squareIconBytes
                    else -> null
                }
            },
        )

        val result = fetcher.fetchLogo(CarrierIdentity(displayName = "Acme Wireless", countryIso = "us"))
        assertTrue(result is LogoFetchResult.Success)
        val success = result as LogoFetchResult.Success
        assertEquals(squareIconUrl, success.sourceUrl)
        assertEquals(256, success.bitmap.width)
        assertEquals(256, success.bitmap.height)
        assertTrue(requestedUrls.any { it.contains("itunes.apple.com/search") })
        assertTrue(
            requestedUrls.any {
                it.contains("list=search") && it.contains("%28icon+OR+symbol+OR+logo%29")
            },
        )
        assertFalse(requestedUrls.contains(wordmarkThumbUrl))
    }

    @Test
    fun `returns NotFound when Wikidata has only wide P154 wordmark, iTunes has no match, and Commons has no square icon`() {
        val requestedUrls = mutableListOf<String>()
        val wordmarkThumbUrl = "https://upload.wikimedia.org/wikipedia/commons/thumb/360px-Beta_wordmark.png"

        val fetcher = RemoteCarrierLogoFetcher(
            HttpFetcher { url ->
                requestedUrls.add(url)
                when {
                    url.contains("action=wbsearchentities") ->
                        """
                        {
                          "search": [
                            {
                              "id": "Q888",
                              "label": "Beta Telecom",
                              "description": "telecommunications company"
                            }
                          ]
                        }
                        """.trimIndent().toByteArray(Charsets.UTF_8)

                    url.contains("action=wbgetentities") && url.contains("ids=Q888") ->
                        """
                        {
                          "entities": {
                            "Q888": {
                              "claims": {
                                "P154": [
                                  {
                                    "rank": "normal",
                                    "mainsnak": {
                                      "datavalue": {
                                        "value": "Beta_Telecom_wordmark.svg",
                                        "type": "string"
                                      }
                                    }
                                  }
                                ]
                              }
                            }
                          }
                        }
                        """.trimIndent().toByteArray(Charsets.UTF_8)

                    url.contains("prop=imageinfo") && url.contains("Beta_Telecom_wordmark.svg") ->
                        """
                        {
                          "query": {
                            "pages": {
                              "501": {
                                "title": "File:Beta_Telecom_wordmark.svg",
                                "imageinfo": [
                                  {
                                    "width": 1000,
                                    "height": 200,
                                    "thumburl": "$wordmarkThumbUrl"
                                  }
                                ]
                              }
                            }
                          }
                        }
                        """.trimIndent().toByteArray(Charsets.UTF_8)

                    url.contains("itunes.apple.com/search") ->
                        """{"results": []}""".toByteArray(Charsets.UTF_8)

                    url.contains("list=search") && url.contains("srnamespace=6") ->
                        """
                        {
                          "query": {
                            "search": [
                              {"title": "File:Beta_horizontal_logo.png"}
                            ]
                          }
                        }
                        """.trimIndent().toByteArray(Charsets.UTF_8)

                    url.contains("prop=imageinfo") && url.contains("Beta_horizontal_logo.png") ->
                        """
                        {
                          "query": {
                            "pages": {
                              "502": {
                                "title": "File:Beta_horizontal_logo.png",
                                "imageinfo": [
                                  {
                                    "width": 900,
                                    "height": 300,
                                    "url": "https://upload.wikimedia.org/wikipedia/commons/Beta_horizontal_logo.png"
                                  }
                                ]
                              }
                            }
                          }
                        }
                        """.trimIndent().toByteArray(Charsets.UTF_8)

                    else -> null
                }
            },
        )

        val result = fetcher.fetchLogo(CarrierIdentity(displayName = "Beta Telecom", countryIso = "us"))
        assertEquals(LogoFetchResult.NotFound, result)
        assertFalse(requestedUrls.contains(wordmarkThumbUrl))
        assertTrue(requestedUrls.any { it.contains("itunes.apple.com/search") })
        assertTrue(requestedUrls.any { it.contains("list=search") })
    }

    @Test
    fun `rejects decoded wide bitmap via decodeSquareBitmap when metadata dimensions are missing`() {
        val wideBytes = encodeTestPng(width = 400, height = 100, color = 0xFF224466.toInt())
        val mysteryImageUrl = "https://commons.wikimedia.org/wiki/Special:FilePath/Mystery_emblem.png?width=360"
        val requestedUrls = mutableListOf<String>()

        val fetcher = RemoteCarrierLogoFetcher(
            HttpFetcher { url ->
                requestedUrls.add(url)
                when {
                    url.contains("action=wbsearchentities") ->
                        """
                        {
                          "search": [
                            {
                              "id": "Q901",
                              "label": "Gamma Wireless",
                              "description": "wireless network operator"
                            }
                          ]
                        }
                        """.trimIndent().toByteArray(Charsets.UTF_8)

                    url.contains("action=wbgetentities") && url.contains("ids=Q901") ->
                        """
                        {
                          "entities": {
                            "Q901": {
                              "claims": {
                                "P8972": [
                                  {
                                    "rank": "normal",
                                    "mainsnak": {
                                      "datavalue": {
                                        "value": "Mystery_emblem.png",
                                        "type": "string"
                                      }
                                    }
                                  }
                                ]
                              }
                            }
                          }
                        }
                        """.trimIndent().toByteArray(Charsets.UTF_8)

                    url.contains("prop=imageinfo") && url.contains("Mystery_emblem.png") ->
                        """{"query": {"pages": {}}}""".toByteArray(Charsets.UTF_8)

                    url == mysteryImageUrl -> wideBytes
                    url.contains("itunes.apple.com/search") ->
                        """{"results": []}""".toByteArray(Charsets.UTF_8)
                    url.contains("list=search") ->
                        """{"query": {"search": []}}""".toByteArray(Charsets.UTF_8)
                    else -> null
                }
            },
        )

        val result = fetcher.fetchLogo(CarrierIdentity(displayName = "Gamma Wireless", countryIso = "us"))
        assertEquals(LogoFetchResult.NotFound, result)
        assertTrue(requestedUrls.contains(mysteryImageUrl))
    }

    @Test
    fun `returns NotFound when entity has no P154 claim or carrier is non-network placeholder`() {
        val requestedUrls = mutableListOf<String>()
        val fetcher = RemoteCarrierLogoFetcher(
            HttpFetcher { url ->
                requestedUrls.add(url)
                when {
                    url.contains("action=wbsearchentities") ->
                        """
                        {
                          "search": [
                            {
                              "id": "Q999",
                              "label": "Acme Mobile",
                              "description": "mobile virtual network operator"
                            }
                          ]
                        }
                        """.trimIndent().toByteArray(Charsets.UTF_8)

                    url.contains("action=wbgetentities") ->
                        """{"entities": {"Q999": {"claims": {}}}}""".toByteArray(Charsets.UTF_8)

                    else -> null
                }
            },
        )

        assertEquals(LogoFetchResult.NotFound, fetcher.fetchLogo(CarrierIdentity.noService()))
        assertEquals(LogoFetchResult.NotFound, fetcher.fetchLogo(CarrierIdentity("   ")))
        assertEquals(0, requestedUrls.size)

        val missingClaimResult = fetcher.fetchLogo(CarrierIdentity("Acme Mobile"))
        assertEquals(LogoFetchResult.NotFound, missingClaimResult)
        assertTrue(requestedUrls.any { it.contains("wbgetentities") })
        assertTrue(requestedUrls.any { it.contains("itunes.apple.com/search") })
        assertTrue(requestedUrls.any { it.contains("list=search") })
    }

    @Test
    fun `returns NetworkError when HttpFetcher throws IOException`() {
        val fetcher = RemoteCarrierLogoFetcher(
            HttpFetcher {
                throw IOException("Connection timed out")
            },
        )

        val result = fetcher.fetchLogo(CarrierIdentity("T-Mobile"))
        assertTrue(result is LogoFetchResult.NetworkError)
        assertEquals("Connection timed out", (result as LogoFetchResult.NetworkError).message)
    }

    @Test
    fun `returns Success when Wikidata throws IOException but iTunes succeeds`() {
        val iconBytes = encodeTestPng(width = 512, height = 512, color = 0xFFE20074.toInt())
        val iconUrl = "https://is1-ssl.mzstatic.com/image/thumb/T-Life/512x512bb.jpg"

        val fetcher = RemoteCarrierLogoFetcher(
            HttpFetcher { url ->
                when {
                    url.contains("wikidata.org") -> throw IOException("Wikidata unreachable")
                    url.contains("itunes.apple.com/search") ->
                        """
                        {
                          "results": [
                            {
                              "trackName": "T-Life",
                              "sellerName": "T-Mobile USA, Inc.",
                              "primaryGenreName": "Utilities",
                              "artworkUrl512": "$iconUrl"
                            }
                          ]
                        }
                        """.trimIndent().toByteArray(Charsets.UTF_8)
                    url == iconUrl -> iconBytes
                    else -> null
                }
            },
        )

        val result = fetcher.fetchLogo(CarrierIdentity(displayName = "T-Mobile", countryIso = "us"))
        assertTrue(result is LogoFetchResult.Success)
        assertEquals(iconUrl, (result as LogoFetchResult.Success).sourceUrl)
    }

    private fun encodeTestPng(width: Int, height: Int, color: Int): ByteArray {
        val bitmap = Bitmap.createBitmap(width, height, Bitmap.Config.ARGB_8888)
        bitmap.eraseColor(color)
        val out = ByteArrayOutputStream()
        bitmap.compress(Bitmap.CompressFormat.PNG, 100, out)
        bitmap.recycle()
        return out.toByteArray()
    }
}
