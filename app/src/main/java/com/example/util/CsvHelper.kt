package com.example.util

import android.content.Context
import android.net.Uri
import com.example.data.network.CustomerDto
import com.example.data.network.ProductDto
import com.example.data.network.ProductUnitDto
import com.example.data.network.SupplierDto

object CsvHelper {
    fun readLines(context: Context, uri: Uri): List<List<String>> {
        val content = context.contentResolver.openInputStream(uri)?.bufferedReader()?.use { it.readText() }
            ?: return emptyList()
        return content.lines()
            .map { it.trim() }
            .filter { it.isNotEmpty() }
            .map { line -> line.split(",").map { it.trim().trim('"') } }
    }

    fun parseCustomers(lines: List<List<String>>): List<CustomerDto> {
        val data = if (lines.firstOrNull()?.firstOrNull()?.contains("name", ignoreCase = true) == true ||
            lines.firstOrNull()?.firstOrNull()?.contains("الاسم") == true
        ) lines.drop(1) else lines
        return data.mapNotNull { cols ->
            val name = cols.getOrNull(0)?.takeIf { it.isNotBlank() } ?: return@mapNotNull null
            val openBd = MoneyMath.bdOrNull(cols.getOrNull(3)) ?: java.math.BigDecimal.ZERO
            CustomerDto(
                name = name,
                phone = cols.getOrNull(1),
                address = cols.getOrNull(2),
                openingBalance = openBd.toDouble(),
                balanceType = cols.getOrNull(4)?.ifBlank { "debit" } ?: "debit",
                openingBalanceDecimal = MoneyMath.formatDecimal(openBd)
            )
        }
    }

    fun parseSuppliers(lines: List<List<String>>): List<SupplierDto> {
        val data = if (lines.firstOrNull()?.firstOrNull()?.contains("name", ignoreCase = true) == true ||
            lines.firstOrNull()?.firstOrNull()?.contains("الاسم") == true
        ) lines.drop(1) else lines
        return data.mapNotNull { cols ->
            val name = cols.getOrNull(0)?.takeIf { it.isNotBlank() } ?: return@mapNotNull null
            val openBd = MoneyMath.bdOrNull(cols.getOrNull(3)) ?: java.math.BigDecimal.ZERO
            SupplierDto(
                name = name,
                phone = cols.getOrNull(1),
                address = cols.getOrNull(2),
                openingBalance = openBd.toDouble(),
                balanceType = cols.getOrNull(4)?.ifBlank { "credit" } ?: "credit",
                openingBalanceDecimal = MoneyMath.formatDecimal(openBd)
            )
        }
    }

    fun parseProducts(lines: List<List<String>>, defaultCategoryId: Int, defaultUnitId: Int): List<ProductDto> {
        val data = if (lines.firstOrNull()?.firstOrNull()?.contains("name", ignoreCase = true) == true ||
            lines.firstOrNull()?.firstOrNull()?.contains("الاسم") == true
        ) lines.drop(1) else lines
        return data.mapNotNull { cols ->
            val name = cols.getOrNull(0)?.takeIf { it.isNotBlank() } ?: return@mapNotNull null
            val saleBd = MoneyMath.bdOrNull(cols.getOrNull(2)) ?: java.math.BigDecimal("100.00")
            val purchaseBd = MoneyMath.bdOrNull(cols.getOrNull(3)) ?: java.math.BigDecimal("70.00")
            val qtyBd = MoneyMath.bdOrNull(cols.getOrNull(4)) ?: java.math.BigDecimal.ZERO
            ProductDto(
                name = name,
                barcode = cols.getOrNull(1),
                categoryId = defaultCategoryId,
                warehouseId = 1,
                currentQuantity = qtyBd.toDouble(),
                currentQuantityDecimal = MoneyMath.formatDecimal(qtyBd),
                units = listOf(
                    ProductUnitDto(
                        unitId = defaultUnitId,
                        isBaseUnit = true,
                        factor = 1.0,
                        salePrice = saleBd.toDouble(),
                        purchasePrice = purchaseBd.toDouble(),
                        costPrice = purchaseBd.toDouble(),
                        factorDecimal = "1",
                        salePriceDecimal = MoneyMath.formatDecimal(saleBd),
                        purchasePriceDecimal = MoneyMath.formatDecimal(purchaseBd),
                        costPriceDecimal = MoneyMath.formatDecimal(purchaseBd)
                    )
                )
            )
        }
    }
}
