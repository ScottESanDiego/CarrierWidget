package com.example.androidappbuild

import com.example.androidappbuild.network.carrierDirectoryDisplayName
import com.example.androidappbuild.network.parseCarrierDirectory
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertThrows
import org.junit.Test

class CarrierDirectoryTest {
    @Test
    fun `groups both T-Mobile network codes and excludes shared-network SIM matches`() {
        val names = parse(
            """
            carrier_id {
              canonical_id: 1
              carrier_name: "T-Mobile - US"
              carrier_attribute {
                mccmnc_tuple: "310240"
                mccmnc_tuple: "310260"
              }
            }
            carrier_id {
              canonical_id: 2
              carrier_name: "Mint Mobile"
              carrier_attribute {
                mccmnc_tuple: "310240"
                gid1: "01"
              }
            }
            carrier_id {
              canonical_id: 3
              carrier_name: "A SIM provider"
              carrier_attribute {
                mccmnc_tuple: "310260"
              }
              parent_canonical_id: 1
            }
            version: 1
            """,
        )

        assertEquals("T-Mobile", carrierDirectoryDisplayName(names.getValue("310240"), "us"))
        assertEquals("T-Mobile", carrierDirectoryDisplayName(names.getValue("310260"), null))
        assertEquals(2, names.size)
    }

    @Test
    fun `reads unconditional attributes and escaped names from any country`() {
        val names = parse(
            """
            carrier_id {
              canonical_id: 1
              carrier_name: "R\303\251seau mobile"
              carrier_attribute {
                mccmnc_tuple: "20801"
              }
              carrier_attribute {
                mccmnc_tuple: "20810"
                spn: "Subscriber"
              }
            }
            carrier_id {
              canonical_id: 2
              carrier_name: "ネットワーク"
              carrier_attribute {
                mccmnc_tuple: "44010"
              }
            }
            version: 1
            """,
        )

        assertEquals(mapOf("20801" to "Réseau mobile", "44010" to "ネットワーク"), names)
    }

    @Test
    fun `omits ambiguous network codes and accepts consistent duplicate names`() {
        val names = parse(
            """
            carrier_id {
              canonical_id: 1
              carrier_name: "Network One"
              carrier_attribute {
                mccmnc_tuple: "23410"
                mccmnc_tuple: "23415"
              }
            }
            carrier_id {
              canonical_id: 2
              carrier_name: "Network Two"
              carrier_attribute {
                mccmnc_tuple: "23410"
              }
            }
            carrier_id {
              canonical_id: 3
              carrier_name: "Network One"
              carrier_attribute {
                mccmnc_tuple: "23415"
              }
            }
            version: 1
            """,
        )

        assertNull(names["23410"])
        assertEquals("Network One", names["23415"])
    }

    @Test
    fun `omits explicit virtual and unknown operator placeholders`() {
        val names = parse(
            """
            carrier_id {
              canonical_id: 1
              carrier_name: "DOCOMO MVNO"
              carrier_attribute {
                mccmnc_tuple: "44010"
              }
            }
            carrier_id {
              canonical_id: 2
              carrier_name: "Unknown"
              carrier_attribute {
                mccmnc_tuple: "24408"
              }
            }
            version: 1
            """,
        )

        assertEquals(emptyMap<String, String>(), names)
    }

    @Test
    fun `rejects incomplete directory data`() {
        assertThrows(IllegalArgumentException::class.java) { parse("carrier_id {") }
    }

    @Test
    fun `preserves other suffixes in carrier names`() {
        assertEquals("Carrier - UK", carrierDirectoryDisplayName("Carrier - UK", "US"))
        assertEquals("Carrier - Mobile", carrierDirectoryDisplayName("Carrier - Mobile", null))
    }

    private fun parse(text: String): Map<String, String> =
        parseCarrierDirectory(text.trimIndent().reader())
}
