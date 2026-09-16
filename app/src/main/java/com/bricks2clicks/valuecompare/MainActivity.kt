package com.bricks2clicks.valuecompare

import android.content.Context
import android.graphics.Bitmap
import android.graphics.BitmapFactory
import android.net.Uri
import android.os.Bundle
import android.widget.Toast
import androidx.activity.ComponentActivity
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.compose.setContent
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.Add
import androidx.compose.material.icons.filled.CameraAlt
import androidx.compose.material.icons.filled.Delete
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.core.content.FileProvider
import androidx.lifecycle.viewmodel.compose.viewModel
import com.google.mlkit.vision.common.InputImage
import com.google.mlkit.vision.text.TextRecognition
import com.google.mlkit.vision.text.latin.TextRecognizerOptions
import java.io.File
import java.util.UUID
import kotlin.math.roundToInt

// ---------- Domain ----------

enum class UnitType(val label: String, val group: UnitGroup, val toBase: Double) {
    ML("ml", UnitGroup.VOLUME, 1.0),
    L("L", UnitGroup.VOLUME, 1000.0),
    G("g", UnitGroup.WEIGHT, 1.0),
    KG("kg", UnitGroup.WEIGHT, 1000.0),
    PCS("pcs", UnitGroup.COUNT, 1.0)
}

enum class UnitGroup { VOLUME, WEIGHT, COUNT }

data class PriceItem(
    val id: String = UUID.randomUUID().toString(),
    val label: String = "",
    val price: String = "",
    val quantity: String = "",
    val unit: UnitType = UnitType.ML
)

data class RankedItem(
    val item: PriceItem,
    val pricePerBaseUnit: Double,
    val displayPer100: Double,
    val isBest: Boolean,
    val percentMoreExpensiveThanBest: Double
)

// ---------- OCR parsing ----------

object ScanParser {
    // Matches "$3.50", "3.50", "$ 3.5" etc. Prefers a $ sign if present.
    private val priceWithDollar = Regex("""\$\s?(\d+(?:\.\d{1,2})?)""")
    private val plainDecimal = Regex("""\b(\d+\.\d{1,2})\b""")

    // Matches "150ml", "60 ml", "1.5L", "500g", "2kg", "12 pcs"
    private val quantityUnit = Regex(
        """(\d+(?:\.\d+)?)\s?(ml|milliliter|millilitre|l|litre|liter|g|gram|kg|kilogram|pcs|pc|pack)""",
        RegexOption.IGNORE_CASE
    )

    fun extractPrice(text: String): String? {
        priceWithDollar.find(text)?.let { return it.groupValues[1] }
        plainDecimal.find(text)?.let { return it.groupValues[1] }
        return null
    }

    fun extractQuantityAndUnit(text: String): Pair<String, UnitType>? {
        val match = quantityUnit.find(text) ?: return null
        val qty = match.groupValues[1]
        val rawUnit = match.groupValues[2].lowercase()
        val unit = when {
            rawUnit.startsWith("ml") || rawUnit.contains("millilit") -> UnitType.ML
            rawUnit == "l" || rawUnit.contains("lit") -> UnitType.L
            rawUnit == "kg" || rawUnit.contains("kilogram") -> UnitType.KG
            rawUnit == "g" || rawUnit.contains("gram") -> UnitType.G
            rawUnit.startsWith("pc") || rawUnit == "pack" -> UnitType.PCS
            else -> return null
        }
        return qty to unit
    }
}

// ---------- ViewModel ----------

class CompareViewModel : androidx.lifecycle.ViewModel() {
    var items by mutableStateOf(
        listOf(PriceItem(label = "Item A"), PriceItem(label = "Item B"))
    )
        private set

    fun addItem() {
        val nextLabel = "Item ${('A' + items.size)}"
        items = items + PriceItem(label = nextLabel)
    }

    fun removeItem(id: String) {
        items = items.filter { it.id != id }
    }

    fun updateItem(updated: PriceItem) {
        items = items.map { if (it.id == updated.id) updated else it }
    }

    fun results(): List<RankedItem> {
        val valid = items.mapNotNull { item ->
            val price = item.price.toDoubleOrNull()
            val qty = item.quantity.toDoubleOrNull()
            if (price != null && qty != null && qty > 0) {
                val baseQty = qty * item.unit.toBase
                val pricePerBase = price / baseQty
                Triple(item, pricePerBase, item.unit.group)
            } else null
        }
        if (valid.isEmpty()) return emptyList()

        val groupCounts = valid.groupingBy { it.third }.eachCount()
        val dominantGroup = groupCounts.maxByOrNull { it.value }?.key
        val comparable = valid.filter { it.third == dominantGroup }

        val minPrice = comparable.minOf { it.second }

        return comparable
            .sortedBy { it.second }
            .map { (item, pricePerBase, _) ->
                val per100 = pricePerBase * 100.0
                val pctMore = if (minPrice > 0) ((pricePerBase - minPrice) / minPrice) * 100.0 else 0.0
                RankedItem(
                    item = item,
                    pricePerBaseUnit = pricePerBase,
                    displayPer100 = per100,
                    isBest = pricePerBase == minPrice,
                    percentMoreExpensiveThanBest = pctMore
                )
            }
    }
}

// ---------- UI ----------

class MainActivity : ComponentActivity() {
    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        setContent {
            MaterialTheme {
                Surface(modifier = Modifier.fillMaxSize()) {
                    CompareScreen()
                }
            }
        }
    }
}

@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun CompareScreen(viewModel: CompareViewModel = viewModel()) {
    val results = viewModel.results()

    Scaffold(
        topBar = {
            TopAppBar(title = { Text("Which is more worth it?") })
        },
        floatingActionButton = {
            FloatingActionButton(onClick = { viewModel.addItem() }) {
                Icon(Icons.Default.Add, contentDescription = "Add item")
            }
        }
    ) { padding ->
        LazyColumn(
            modifier = Modifier
                .fillMaxSize()
                .padding(padding)
                .padding(16.dp),
            verticalArrangement = Arrangement.spacedBy(12.dp)
        ) {
            items(viewModel.items, key = { "input-${it.id}" }) { item ->
                ItemRow(
                    item = item,
                    onChange = { viewModel.updateItem(it) },
                    onDelete = { viewModel.removeItem(item.id) },
                    canDelete = viewModel.items.size > 1
                )
            }

            if (results.isNotEmpty()) {
                item {
                    Spacer(Modifier.height(8.dp))
                    Text(
                        "Results",
                        fontSize = 18.sp,
                        fontWeight = FontWeight.Bold
                    )
                }
                items(results, key = { "result-${it.item.id}" }) { ranked ->
                    ResultRow(ranked)
                }
            }
        }
    }
}

private fun createTempImageFile(context: Context): Pair<File, Uri> {
    val file = File.createTempFile("scan_", ".jpg", context.cacheDir)
    val uri = FileProvider.getUriForFile(
        context,
        "${context.packageName}.fileprovider",
        file
    )
    return file to uri
}

private fun decodeSampledBitmap(file: File, maxDim: Int = 1600): Bitmap? {
    val opts = BitmapFactory.Options().apply { inJustDecodeBounds = true }
    BitmapFactory.decodeFile(file.absolutePath, opts)
    var sample = 1
    while (opts.outWidth / sample > maxDim || opts.outHeight / sample > maxDim) {
        sample *= 2
    }
    val fullOpts = BitmapFactory.Options().apply { inSampleSize = sample }
    return BitmapFactory.decodeFile(file.absolutePath, fullOpts)
}

@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun ItemRow(
    item: PriceItem,
    onChange: (PriceItem) -> Unit,
    onDelete: () -> Unit,
    canDelete: Boolean
) {
    val context = LocalContext.current
    var pendingFile by remember { mutableStateOf<File?>(null) }
    var isScanning by remember { mutableStateOf(false) }

    val cameraLauncher = rememberLauncherForActivityResult(
        contract = ActivityResultContracts.TakePicture()
    ) { success ->
        val file = pendingFile
        if (!success || file == null) {
            isScanning = false
            return@rememberLauncherForActivityResult
        }
        val bitmap = decodeSampledBitmap(file)
        if (bitmap == null) {
            isScanning = false
            Toast.makeText(context, "Couldn't read photo", Toast.LENGTH_SHORT).show()
            return@rememberLauncherForActivityResult
        }
        val image = InputImage.fromBitmap(bitmap, 0)
        val recognizer = TextRecognition.getClient(TextRecognizerOptions.DEFAULT_OPTIONS)
        recognizer.process(image)
            .addOnSuccessListener { visionText ->
                isScanning = false
                val text = visionText.text
                val price = ScanParser.extractPrice(text)
                val qtyUnit = ScanParser.extractQuantityAndUnit(text)
                if (price == null && qtyUnit == null) {
                    Toast.makeText(context, "Couldn't find a price or quantity in that photo", Toast.LENGTH_SHORT).show()
                    return@addOnSuccessListener
                }
                onChange(
                    item.copy(
                        price = price ?: item.price,
                        quantity = qtyUnit?.first ?: item.quantity,
                        unit = qtyUnit?.second ?: item.unit
                    )
                )
            }
            .addOnFailureListener {
                isScanning = false
                Toast.makeText(context, "Scan failed: ${it.message}", Toast.LENGTH_SHORT).show()
            }
    }

    ElevatedCard {
        Column(Modifier.padding(12.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
            Row(verticalAlignment = Alignment.CenterVertically) {
                OutlinedTextField(
                    value = item.label,
                    onValueChange = { onChange(item.copy(label = it)) },
                    label = { Text("Name") },
                    modifier = Modifier.weight(1f),
                    singleLine = true
                )
                IconButton(
                    onClick = {
                        isScanning = true
                        val (file, uri) = createTempImageFile(context)
                        pendingFile = file
                        cameraLauncher.launch(uri)
                    },
                    enabled = !isScanning
                ) {
                    if (isScanning) {
                        CircularProgressIndicator(modifier = Modifier.size(20.dp), strokeWidth = 2.dp)
                    } else {
                        Icon(Icons.Default.CameraAlt, contentDescription = "Scan price tag")
                    }
                }
                if (canDelete) {
                    IconButton(onClick = onDelete) {
                        Icon(Icons.Default.Delete, contentDescription = "Remove")
                    }
                }
            }
            Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                OutlinedTextField(
                    value = item.price,
                    onValueChange = { onChange(item.copy(price = it.filter { c -> c.isDigit() || c == '.' })) },
                    label = { Text("Price $") },
                    modifier = Modifier.weight(1f),
                    singleLine = true
                )
                OutlinedTextField(
                    value = item.quantity,
                    onValueChange = { onChange(item.copy(quantity = it.filter { c -> c.isDigit() || c == '.' })) },
                    label = { Text("Qty") },
                    modifier = Modifier.weight(1f),
                    singleLine = true
                )
                UnitDropdown(
                    selected = item.unit,
                    onSelected = { onChange(item.copy(unit = it)) },
                    modifier = Modifier.weight(1f)
                )
            }
        }
    }
}

@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun UnitDropdown(selected: UnitType, onSelected: (UnitType) -> Unit, modifier: Modifier = Modifier) {
    var expanded by remember { mutableStateOf(false) }
    ExposedDropdownMenuBox(expanded = expanded, onExpandedChange = { expanded = it }, modifier = modifier) {
        OutlinedTextField(
            value = selected.label,
            onValueChange = {},
            readOnly = true,
            label = { Text("Unit") },
            modifier = Modifier.menuAnchor(),
            trailingIcon = { ExposedDropdownMenuDefaults.TrailingIcon(expanded = expanded) }
        )
        ExposedDropdownMenu(expanded = expanded, onDismissRequest = { expanded = false }) {
            UnitType.values().forEach { unit ->
                DropdownMenuItem(
                    text = { Text(unit.label) },
                    onClick = {
                        onSelected(unit)
                        expanded = false
                    }
                )
            }
        }
    }
}

@Composable
fun ResultRow(ranked: RankedItem) {
    val bg = if (ranked.isBest) Color(0xFFDFF5E1) else Color(0xFFF5F5F5)
    val per100Unit = when (ranked.item.unit.group) {
        UnitGroup.VOLUME -> "100ml"
        UnitGroup.WEIGHT -> "100g"
        UnitGroup.COUNT -> "unit"
    }
    Column(
        modifier = Modifier
            .fillMaxWidth()
            .clip(RoundedCornerShape(12.dp))
            .background(bg)
            .padding(12.dp)
    ) {
        Row(
            modifier = Modifier.fillMaxWidth(),
            horizontalArrangement = Arrangement.SpaceBetween,
            verticalAlignment = Alignment.CenterVertically
        ) {
            Text(
                text = (if (ranked.isBest) "👉 " else "") + ranked.item.label.ifBlank { "Item" },
                fontWeight = FontWeight.Bold
            )
            if (ranked.isBest) {
                Text("BEST VALUE", color = Color(0xFF2E7D32), fontWeight = FontWeight.Bold, fontSize = 12.sp)
            }
        }
        Spacer(Modifier.height(4.dp))
        Text("$${"%.4f".format(ranked.displayPer100 / 100)}/${ranked.item.unit.label} · $${"%.2f".format(ranked.displayPer100)} per $per100Unit")
        if (!ranked.isBest) {
            val pct = (ranked.percentMoreExpensiveThanBest * 10).roundToInt() / 10.0
            Text(
                "$pct% more expensive per unit than the best option",
                color = Color(0xFFB71C1C),
                fontSize = 13.sp
            )
        }
    }
}
