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
            CustomerDto(
                name = name,
                phone = cols.getOrNull(1),
                address = cols.getOrNull(2),
                openingBalance = cols.getOrNull(3)?.toDoubleOrNull() ?: 0.0,
                balanceType = cols.getOrNull(4)?.ifBlank { "debit" } ?: "debit"
            )
        }
    }

    fun parseSuppliers(lines: List<List<String>>): List<SupplierDto> {
        val data = if (lines.firstOrNull()?.firstOrNull()?.contains("name", ignoreCase = true) == true ||
            lines.firstOrNull()?.firstOrNull()?.contains("الاسم") == true
        ) lines.drop(1) else lines
        return data.mapNotNull { cols ->
            val name = cols.getOrNull(0)?.takeIf { it.isNotBlank() } ?: return@mapNotNull null
            SupplierDto(
                name = name,
                phone = cols.getOrNull(1),
                address = cols.getOrNull(2),
                openingBalance = cols.getOrNull(3)?.toDoubleOrNull() ?: 0.0,
                balanceType = cols.getOrNull(4)?.ifBlank { "credit" } ?: "credit"
            )
        }
    }

    fun parseProducts(lines: List<List<String>>, defaultCategoryId: Int, defaultUnitId: Int): List<ProductDto> {
        val data = if (lines.firstOrNull()?.firstOrNull()?.contains("name", ignoreCase = true) == true ||
            lines.firstOrNull()?.firstOrNull()?.contains("الاسم") == true
        ) lines.drop(1) else lines
        return data.mapNotNull { cols ->
            val name = cols.getOrNull(0)?.takeIf { it.isNotBlank() } ?: return@mapNotNull null
            val salePrice = cols.getOrNull(2)?.toDoubleOrNull() ?: 100.0
            val purchasePrice = cols.getOrNull(3)?.toDoubleOrNull() ?: 70.0
            val qty = cols.getOrNull(4)?.toDoubleOrNull() ?: 0.0
            ProductDto(
                name = name,
                barcode = cols.getOrNull(1),
                categoryId = defaultCategoryId,
                warehouseId = 1,
                currentQuantity = qty,
                units = listOf(
                    ProductUnitDto(
                        unitId = defaultUnitId,
                        isBaseUnit = true,
                        factor = 1.0,
                        salePrice = salePrice,
                        purchasePrice = purchasePrice,
                        costPrice = purchasePrice
                    )
                )
            )
        }
    }
}
