package com.mould3r.android

import android.net.Uri
import android.os.Bundle
import android.provider.OpenableColumns
import androidx.activity.ComponentActivity
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.compose.setContent
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.Button
import androidx.compose.material3.ButtonDefaults
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Surface
import androidx.compose.material3.Slider
import androidx.compose.material3.Text
import androidx.compose.material3.darkColorScheme
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.viewinterop.AndroidView
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import java.io.File
import java.util.concurrent.Executors

class MainActivity : ComponentActivity() {
    private val ioExecutor = Executors.newSingleThreadExecutor()

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        setContent {
            MaterialTheme(colorScheme = darkColorScheme(
                primary = Color(0xFF8CB8FF),
                secondary = Color(0xFF9ADBC8),
                background = Color(0xFF101318),
                surface = Color(0xFF191E25)
            )) {
                Mould3rHome(
                    displayName = { uri -> queryDisplayName(uri) },
                    showSplitSolid = { partIndex, done ->
                        ioExecutor.execute {
                            val vertices = runCatching { NativeModelBridge.getSplitSolidVertices(partIndex) }.getOrDefault(floatArrayOf())
                            val indices = runCatching { NativeModelBridge.getSplitSolidIndices(partIndex) }.getOrDefault(intArrayOf())
                            runOnUiThread { done(vertices, indices) }
                        }
                    },
                    analyzeUndercuts = { axis, done ->
                        ioExecutor.execute {
                            val result = runCatching { NativeModelBridge.analyzeUndercuts(axis) }
                                .getOrElse { error -> "Undercut scan error: " + (error.message ?: "unknown error") }
                            val points = if (result.startsWith("Pull ")) runCatching {
                                NativeModelBridge.getUndercutCandidatePoints()
                            }.getOrDefault(floatArrayOf()) else floatArrayOf()
                            val faceIds = if (result.startsWith("Pull ")) runCatching {
                                NativeModelBridge.getUndercutCandidateFaceIds()
                            }.getOrDefault(intArrayOf()) else intArrayOf()
                            val regionIds = if (result.startsWith("Pull ")) runCatching {
                                NativeModelBridge.getUndercutCandidateRegionIds()
                            }.getOrDefault(intArrayOf()) else intArrayOf()
                            runOnUiThread { done(result, points, faceIds, regionIds) }
                        }
                    },
                    analyzePartingSplit = { axis, offset, done ->
                        ioExecutor.execute {
                            val result = runCatching { NativeModelBridge.splitModelByPlane(axis, offset) }
                                .getOrElse { error -> "BREP split error: ${error.message ?: "unknown error"}" }
                            val count = if (result.startsWith("BREP split successful")) NativeModelBridge.getSplitSolidCount() else 0
                            runOnUiThread { done(result, count) }
                        }
                    },
                    extractBoundaryEdges = { faceIds, done ->
                        ioExecutor.execute {
                            val edges = runCatching { NativeModelBridge.getSelectedFaceBoundaryEdges(faceIds) }.getOrDefault(floatArrayOf())
                            runOnUiThread { done(edges) }
                        }
                    },
                    cacheDocument = { uri, done ->
                        ioExecutor.execute {
                            val result = runCatching {
                                val model = ModelDocumentCache.copyToCache(this, uri)
                                val status = runCatching {
                                    NativeModelBridge.inspectLocalFile(model.file.absolutePath)
                                }.getOrElse { error ->
                                    "Native bridge unavailable: ${error.message ?: "load failed"}"
                                }
                                val mesh = if (status.startsWith("Import successful")) {
                                    Triple(NativeModelBridge.getLastMeshVertices(), NativeModelBridge.getLastMeshIndices(), NativeModelBridge.getLastMeshFaceIds())
                                } else Triple(FloatArray(0), IntArray(0), IntArray(0))
                                Triple(model, status, mesh)
                            }
                            runOnUiThread { done(result) }
                        }
                    }
                )
            }
        }
    }

    override fun onDestroy() {
        ioExecutor.shutdown()
        super.onDestroy()
    }

    private fun queryDisplayName(uri: Uri): String {
        var name = uri.lastPathSegment ?: "Selected model"
        contentResolver.query(uri, arrayOf(OpenableColumns.DISPLAY_NAME), null, null, null)
            ?.use { cursor ->
                if (cursor.moveToFirst()) {
                    val index = cursor.getColumnIndex(OpenableColumns.DISPLAY_NAME)
                    if (index >= 0) name = cursor.getString(index) ?: name
                }
            }
        return name
    }
}

@Composable
private fun Mould3rHome(
    displayName: (Uri) -> String,
    cacheDocument: (Uri, (Result<Triple<ModelDocumentCache.CachedModel, String, Triple<FloatArray, IntArray, IntArray>>>) -> Unit) -> Unit,
    extractBoundaryEdges: (IntArray, (FloatArray) -> Unit) -> Unit,
    analyzePartingSplit: (Int, Float, (String, Int) -> Unit) -> Unit,
    analyzeUndercuts: (Int, (String, FloatArray, IntArray, IntArray) -> Unit) -> Unit,
    showSplitSolid: (Int, (FloatArray, IntArray) -> Unit) -> Unit
) {
    var selectedModel by remember { mutableStateOf<Uri?>(null) }
    var selectedName by remember { mutableStateOf<String?>(null) }
    var cachedPath by remember { mutableStateOf<String?>(null) }
    var importSucceeded by remember { mutableStateOf(false) }
    var meshVertices by remember { mutableStateOf(floatArrayOf()) }
    var meshIndices by remember { mutableStateOf(intArrayOf()) }
    var meshFaceIds by remember { mutableStateOf(intArrayOf()) }
    var boundaryEdges by remember { mutableStateOf(floatArrayOf()) }
    var boundaryStatus by remember { mutableStateOf("") }
    var selectedTriangleIndex by remember { mutableStateOf(intArrayOf()) }
    var pullDirectionAxis by remember { mutableStateOf(2) }
    var undercutStatus by remember { mutableStateOf("") }
    var undercutCandidatePoints by remember { mutableStateOf(floatArrayOf()) }
    var undercutCandidateFaceIds by remember { mutableStateOf(intArrayOf()) }
    var undercutCandidateRegionIds by remember { mutableStateOf(intArrayOf()) }
    var isAnalysingUndercuts by remember { mutableStateOf(false) }
    var partingPlaneAxis by remember { mutableStateOf(2) }
    var partingPlaneOffset by remember { mutableStateOf(0f) }
    var partingSplitStatus by remember { mutableStateOf("") }
    var isSplitting by remember { mutableStateOf(false) }
    var splitSolidCount by remember { mutableStateOf(0) }
    var showingSplitSolid by remember { mutableStateOf(false) }
    var originalMeshVertices by remember { mutableStateOf(floatArrayOf()) }
    var originalMeshIndices by remember { mutableStateOf(intArrayOf()) }
    var originalMeshFaceIds by remember { mutableStateOf(intArrayOf()) }
    var importStatus by remember { mutableStateOf("No model loaded") }
    var isCopying by remember { mutableStateOf(false) }
    var viewport by remember { mutableStateOf<ModelViewport?>(null) }

    val openModel = rememberLauncherForActivityResult(
        contract = ActivityResultContracts.OpenDocument()
    ) { uri ->
        if (uri != null) {
            selectedModel = uri
            selectedName = displayName(uri)
            cachedPath = null
            importSucceeded = false
            selectedTriangleIndex = intArrayOf()
            boundaryEdges = floatArrayOf()
            undercutCandidatePoints = floatArrayOf()
            undercutCandidateFaceIds = intArrayOf()
            undercutCandidateRegionIds = intArrayOf()
            undercutStatus = ""
            boundaryStatus = ""
            importStatus = "Copying model into app storage…"
            isCopying = true
            cacheDocument(uri) { result ->
                result.onSuccess { model ->
                    val (cachedModel, nativeStatus, mesh) = model
                    cachedPath = cachedModel.file.absolutePath
                    selectedName = cachedModel.displayName
                    importStatus = nativeStatus
                    importSucceeded = nativeStatus.startsWith("Import successful")
                    meshVertices = mesh.first
                    meshIndices = mesh.second
                    meshFaceIds = mesh.third
                    originalMeshVertices = mesh.first
                    originalMeshIndices = mesh.second
                    originalMeshFaceIds = mesh.third
                    splitSolidCount = 0
                    showingSplitSolid = false
                    partingSplitStatus = ""
                    selectedTriangleIndex = intArrayOf()
                    boundaryEdges = floatArrayOf()
                    undercutCandidatePoints = floatArrayOf()
                    undercutCandidateFaceIds = intArrayOf()
                    undercutCandidateRegionIds = intArrayOf()
                    undercutStatus = ""
                    boundaryStatus = ""
                }.onFailure { error ->
                    importStatus = error.message ?: "Could not read selected file"
                }
                isCopying = false
            }
        }
    }

    Surface(modifier = Modifier.fillMaxSize(), color = MaterialTheme.colorScheme.background) {
        Column(
            modifier = Modifier.fillMaxSize().padding(20.dp),
            verticalArrangement = Arrangement.spacedBy(18.dp)
        ) {
            Row(verticalAlignment = Alignment.CenterVertically) {
                Column(modifier = Modifier.weight(1f)) {
                    Text("MOULD3R", fontSize = 13.sp, color = MaterialTheme.colorScheme.primary,
                        fontWeight = FontWeight.Bold, letterSpacing = 2.sp)
                    Text("Mould design studio", fontSize = 25.sp, fontWeight = FontWeight.SemiBold)
                }
                Text("0.4 DEV", color = MaterialTheme.colorScheme.secondary, fontSize = 11.sp)
            }

            Box(
                modifier = Modifier.fillMaxWidth().weight(1f)
                    .background(Color(0xFF080B10), RoundedCornerShape(20.dp)),
                contentAlignment = Alignment.Center
            ) {
                if (importSucceeded && meshVertices.isNotEmpty() && meshIndices.isNotEmpty()) {
                    AndroidView(
                        modifier = Modifier.fillMaxSize(),
                        factory = { context -> ModelViewport(context).also { view ->
                            viewport = view
                            view.onFacesSelected = {
                                selectedTriangleIndex = it
                                boundaryEdges = floatArrayOf()
                                boundaryStatus = ""
                            }
                            view.setMesh(meshVertices, meshIndices, meshFaceIds)
                            view.setBoundaryEdges(boundaryEdges)
                            view.setUndercutCandidatePoints(undercutCandidatePoints)
                            view.setUndercutCandidateFaceRegions(undercutCandidateFaceIds, undercutCandidateRegionIds)
                            view.setPartingPlane(partingPlaneAxis, partingPlaneOffset)
                        } },
                        update = { view ->
                            viewport = view
                            view.onFacesSelected = {
                                selectedTriangleIndex = it
                                boundaryEdges = floatArrayOf()
                                boundaryStatus = ""
                            }
                            view.setMesh(meshVertices, meshIndices, meshFaceIds)
                            view.setBoundaryEdges(boundaryEdges)
                            view.setUndercutCandidatePoints(undercutCandidatePoints)
                            view.setUndercutCandidateFaceRegions(undercutCandidateFaceIds, undercutCandidateRegionIds)
                            view.setPartingPlane(partingPlaneAxis, partingPlaneOffset)
                        }
                    )
                } else {
                    Column(horizontalAlignment = Alignment.CenterHorizontally) {
                        Box(
                            modifier = Modifier.size(76.dp)
                                .background(Color(0xFF1B2A3B), RoundedCornerShape(22.dp)),
                            contentAlignment = Alignment.Center
                        ) {
                            Text("3D", color = MaterialTheme.colorScheme.primary,
                                fontSize = 28.sp, fontWeight = FontWeight.Bold)
                        }
                        Spacer(Modifier.height(18.dp))
                        Text("3D workspace", fontSize = 19.sp, fontWeight = FontWeight.Medium)
                        Text(
                            if (cachedPath != null) "File copied, but geometry import did not succeed"
                            else "Open a STEP, STL or OBJ model to inspect its geometry",
                            color = Color(0xFF9AA6B5), fontSize = 13.sp
                        )
                        if (selectedName != null) {
                            Spacer(Modifier.height(8.dp))
                            Text(selectedName!!, color = MaterialTheme.colorScheme.secondary,
                                fontSize = 12.sp, maxLines = 2)
                        }
                    }
                }
            }

            if (importSucceeded && meshVertices.isNotEmpty()) {
                Row(modifier = Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.SpaceBetween,
                    verticalAlignment = Alignment.CenterVertically) {
                    Text(
                        if (selectedTriangleIndex.isNotEmpty()) "Selected faces: " + selectedTriangleIndex.size + " · " + selectedTriangleIndex.joinToString(", ")
                        else "Tap faces to add/remove · tap empty space to clear",
                        color = if (selectedTriangleIndex.isNotEmpty()) MaterialTheme.colorScheme.secondary else Color(0xFF9AA6B5),
                        fontSize = 12.sp
                    )
                    Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                        Button(onClick = {
                            boundaryStatus = "Extracting boundary…"
                            extractBoundaryEdges(selectedTriangleIndex) { edges ->
                                boundaryEdges = edges
                                viewport?.setBoundaryEdges(edges)
                                boundaryStatus = if (edges.isEmpty()) "No STEP boundary edges found" else "Boundary segments: " + (edges.size / 6)
                            }
                        }, enabled = selectedTriangleIndex.isNotEmpty(),
                            colors = ButtonDefaults.buttonColors(containerColor = Color(0xFF285B48))) {
                            Text("Extract boundary")
                        }
                        Button(onClick = { viewport?.resetView() },
                            colors = ButtonDefaults.buttonColors(containerColor = Color(0xFF263746))) {
                            Text("Reset")
                        }
                    }
                }
            }


            if (importSucceeded && meshVertices.isNotEmpty()) {
                Column(
                    modifier = Modifier.fillMaxWidth()
                        .background(Color(0xFF17231F), RoundedCornerShape(14.dp))
                        .padding(horizontal = 12.dp, vertical = 10.dp),
                    verticalArrangement = Arrangement.spacedBy(6.dp)
                ) {
                    Text("PULL DIRECTION / UNDERCUT SCREEN", color = Color(0xFF9ADBC8),
                        fontSize = 11.sp, fontWeight = FontWeight.Bold)
                    Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                        listOf("X", "Y", "Z").forEachIndexed { index, label ->
                            Button(
                                onClick = { pullDirectionAxis = index },
                                colors = ButtonDefaults.buttonColors(
                                    containerColor = if (pullDirectionAxis == index)
                                        Color(0xFF28644F) else Color(0xFF293342)
                                ),
                                contentPadding = androidx.compose.foundation.layout.PaddingValues(
                                    horizontal = 18.dp, vertical = 6.dp
                                )
                            ) { Text(label) }
                        }
                        Button(
                            onClick = {
                                isAnalysingUndercuts = true
                                undercutStatus = "Scanning STEP face normals…"
                                analyzeUndercuts(pullDirectionAxis) { result, points, faceIds, regionIds ->
                                    undercutStatus = result
                                    undercutCandidatePoints = points
                                    undercutCandidateFaceIds = faceIds
                                    undercutCandidateRegionIds = regionIds
                                    viewport?.setUndercutCandidatePoints(points)
                                    viewport?.setUndercutCandidateFaceRegions(faceIds, regionIds)
                                    isAnalysingUndercuts = false
                                }
                            },
                            enabled = !isAnalysingUndercuts,
                            colors = ButtonDefaults.buttonColors(containerColor = Color(0xFF28644F))
                        ) { Text(if (isAnalysingUndercuts) "Scanning…" else "Analyse") }
                    }
                    Text(
                        undercutStatus.ifEmpty { "Choose the mould opening direction, then scan face orientations." },
                        color = Color(0xFFB8C8C0), fontSize = 11.sp
                    )
                    Text("Each colour = a separate edge-connected side-action candidate region; red crosses = blocked sample points. This is geometric screening, not full mouldability or collision validation.",
                        color = Color(0xFF8794A5), fontSize = 10.sp)
                }
            }
            if (importSucceeded && meshVertices.isNotEmpty()) {
                Column(
                    modifier = Modifier.fillMaxWidth()
                        .background(Color(0xFF171D27), RoundedCornerShape(14.dp))
                        .padding(horizontal = 12.dp, vertical = 8.dp),
                    verticalArrangement = Arrangement.spacedBy(4.dp)
                ) {
                    Row(verticalAlignment = Alignment.CenterVertically) {
                        Text("PARTING PLANE", color = MaterialTheme.colorScheme.secondary,
                            fontSize = 11.sp, fontWeight = FontWeight.Bold,
                            modifier = Modifier.weight(1f))
                        Text(
                            "Normal: " + listOf("X", "Y", "Z")[partingPlaneAxis] +
                                " · Offset: " + String.format("%.2f", partingPlaneOffset),
                            color = Color(0xFFB8A0E8), fontSize = 11.sp
                        )
                    }
                    Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                        listOf("X", "Y", "Z").forEachIndexed { index, label ->
                            Button(
                                onClick = {
                                    partingPlaneAxis = index
                                    viewport?.setPartingPlane(index, partingPlaneOffset)
                                },
                                colors = ButtonDefaults.buttonColors(
                                    containerColor = if (partingPlaneAxis == index)
                                        Color(0xFF654B8B) else Color(0xFF293342)
                                ),
                                contentPadding = androidx.compose.foundation.layout.PaddingValues(
                                    horizontal = 18.dp, vertical = 6.dp
                                )
                            ) { Text(label) }
                        }
                    }
                    Slider(
                        value = partingPlaneOffset,
                        onValueChange = {
                            partingPlaneOffset = it
                            viewport?.setPartingPlane(partingPlaneAxis, it)
                        },
                        valueRange = -0.9f..0.9f
                    )
                    Button(
                        onClick = {
                            isSplitting = true
                            partingSplitStatus = "Running OpenCascade BREP split…"
                            analyzePartingSplit(partingPlaneAxis, partingPlaneOffset) { result, count ->
                                partingSplitStatus = result
                                splitSolidCount = count
                                showingSplitSolid = false
                                isSplitting = false
                            }
                        },
                        enabled = !isSplitting,
                        colors = ButtonDefaults.buttonColors(containerColor = Color(0xFF493A68))
                    ) {
                        Text(if (isSplitting) "Testing…" else "Test real BREP split")
                    }
                    Text("The purple outline is the preview. The test runs a real OpenCascade split and reports resulting solid volumes; it does not yet replace the viewport with the two mould halves.",
                        color = Color(0xFF8794A5), fontSize = 10.sp)
                    if (partingSplitStatus.isNotEmpty()) {
                        Text(partingSplitStatus, color = MaterialTheme.colorScheme.secondary, fontSize = 11.sp)
                    }
                    if (splitSolidCount > 0) {
                        Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                            Button(
                                onClick = {
                                    meshVertices = originalMeshVertices
                                    meshIndices = originalMeshIndices
                                    meshFaceIds = originalMeshFaceIds
                                    showingSplitSolid = false
                                    selectedTriangleIndex = intArrayOf()
                                    boundaryEdges = floatArrayOf()
                                    viewport?.setMesh(meshVertices, meshIndices, meshFaceIds)
                                },
                                colors = ButtonDefaults.buttonColors(containerColor = Color(0xFF293342))
                            ) { Text("Original") }
                            (0 until splitSolidCount).forEach { part ->
                                Button(
                                    onClick = {
                                        showSplitSolid(part) { vertices, indices ->
                                            if (vertices.isNotEmpty() && indices.isNotEmpty()) {
                                                meshVertices = vertices
                                                meshIndices = indices
                                                meshFaceIds = intArrayOf()
                                                showingSplitSolid = true
                                                selectedTriangleIndex = intArrayOf()
                                                boundaryEdges = floatArrayOf()
                                                boundaryStatus = ""
                                                viewport?.setMesh(vertices, indices, intArrayOf())
                                                viewport?.setBoundaryEdges(floatArrayOf())
                                            } else {
                                                partingSplitStatus = "Could not triangulate mould half ${part + 1}."
                                            }
                                        }
                                    },
                                    colors = ButtonDefaults.buttonColors(containerColor = Color(0xFF3B5368))
                                ) { Text("Half ${part + 1}") }
                            }
                        }
                        Text(
                            if (showingSplitSolid) "Showing one extracted BREP mould half. Select Original to return to the full model."
                            else "Split solids are ready. Choose a half to inspect its 3D geometry.",
                            color = Color(0xFF9ADBC8), fontSize = 10.sp
                        )
                    }
                }
            }

            Button(
                onClick = { openModel.launch(arrayOf("*/*")) },
                enabled = !isCopying,
                modifier = Modifier.fillMaxWidth().height(52.dp),
                shape = RoundedCornerShape(14.dp),
                colors = ButtonDefaults.buttonColors(containerColor = Color(0xFF29496B))
            ) {
                Text(if (isCopying) "Preparing model…" else if (selectedModel == null)
                    "Open STEP / STL / OBJ file" else "Choose another model",
                    fontWeight = FontWeight.SemiBold)
            }

            Column(verticalArrangement = Arrangement.spacedBy(10.dp)) {
                Text("PROJECT", color = MaterialTheme.colorScheme.secondary,
                    fontSize = 11.sp, fontWeight = FontWeight.Bold, letterSpacing = 1.5.sp)
                StatusRow("File picker", "Android storage access ready")
                StatusRow("Local model copy", importStatus)
                StatusRow("Geometry import", if (importSucceeded) "OpenCascade · import OK" else "Waiting for a valid import")
                StatusRow("3D viewport and mould tools", "Porting phase")
            }
            if (boundaryStatus.isNotEmpty()) Text(boundaryStatus, color = MaterialTheme.colorScheme.secondary, fontSize = 11.sp)
            Text("Selected STEP face boundaries are drawn in green; internal edges between selected faces are omitted.",
                color = Color(0xFF7F8B99), fontSize = 11.sp)
        }
    }
}

@Composable
private fun StatusRow(title: String, status: String) {
    Row(
        modifier = Modifier.fillMaxWidth()
            .background(MaterialTheme.colorScheme.surface, RoundedCornerShape(12.dp))
            .padding(horizontal = 14.dp, vertical = 13.dp),
        verticalAlignment = Alignment.CenterVertically
    ) {
        Text(title, modifier = Modifier.weight(1f), fontSize = 13.sp)
        Text(status, color = Color(0xFF9AA6B5), fontSize = 11.sp)
    }
}
