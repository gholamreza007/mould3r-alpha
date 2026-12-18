package com.mould3r.android

import android.content.Context
import android.opengl.GLES20
import android.opengl.GLSurfaceView
import android.opengl.Matrix
import android.view.MotionEvent
import kotlin.math.max
import java.nio.ByteBuffer
import java.nio.ByteOrder
import java.nio.FloatBuffer
import java.nio.IntBuffer
import javax.microedition.khronos.egl.EGLConfig
import javax.microedition.khronos.opengles.GL10

/** Touch-operated OpenGL ES 3.0 viewer with STEP face picking. */
class ModelViewport(context: Context) : GLSurfaceView(context) {
    private val modelRenderer = MeshRenderer()
    private var previousX = 0f
    private var previousY = 0f
    private var previousDistance = 0f
    private var downX = 0f
    private var downY = 0f
    private var moved = false
    private var lastVertices: FloatArray? = null
    private var lastIndices: IntArray? = null
    private var lastFaceIds: IntArray? = null
    var onFacesSelected: ((IntArray) -> Unit)? = null

    init {
        setEGLContextClientVersion(3)
        setRenderer(modelRenderer)
        renderMode = RENDERMODE_CONTINUOUSLY
    }

    fun setMesh(vertices: FloatArray, indices: IntArray, faceIds: IntArray) {
        if (lastVertices === vertices && lastIndices === indices && lastFaceIds === faceIds) return
        lastVertices = vertices
        lastIndices = indices
        lastFaceIds = faceIds
        queueEvent { modelRenderer.setMesh(vertices, indices, faceIds) }
    }

    fun resetView() {
        queueEvent { modelRenderer.resetView() }
    }

    fun setBoundaryEdges(edges: FloatArray) {
        queueEvent { modelRenderer.setBoundaryEdges(edges) }
    }

    fun setUndercutCandidatePoints(points: FloatArray) {
        queueEvent { modelRenderer.setUndercutCandidatePoints(points) }
    }

    fun setUndercutCandidateFaceRegions(faceIds: IntArray, regionIds: IntArray) {
        queueEvent { modelRenderer.setUndercutCandidateFaceRegions(faceIds, regionIds) }
    }

    fun setPartingPlane(axis: Int, offset: Float) {
        queueEvent { modelRenderer.setPartingPlane(axis, offset) }
    }

    override fun onTouchEvent(event: MotionEvent): Boolean {
        when (event.actionMasked) {
            MotionEvent.ACTION_DOWN -> {
                previousX = event.x
                previousY = event.y
                downX = event.x
                downY = event.y
                moved = false
                previousDistance = 0f
                return true
            }
            MotionEvent.ACTION_POINTER_DOWN -> {
                previousDistance = spacing(event)
                return true
            }
            MotionEvent.ACTION_MOVE -> {
                if (kotlin.math.abs(event.x - downX) + kotlin.math.abs(event.y - downY) > 12f) moved = true
                if (event.pointerCount >= 2) {
                    val distance = spacing(event)
                    if (previousDistance > 0f && distance > 0f) {
                        val factor = distance / previousDistance
                        queueEvent { modelRenderer.zoom(factor) }
                    }
                    previousDistance = distance
                } else {
                    val dx = event.x - previousX
                    val dy = event.y - previousY
                    queueEvent { modelRenderer.rotate(dx, dy) }
                }
                previousX = event.x
                previousY = event.y
                return true
            }
            MotionEvent.ACTION_UP -> {
                if (!moved) {
                    val x = event.x
                    val y = event.y
                    queueEvent {
                        val triangle = modelRenderer.pick(x, y, width, height)
                        post { onFacesSelected?.invoke(triangle) }
                    }
                    performClick()
                }
                return true
            }
            MotionEvent.ACTION_CANCEL -> return true
        }
        return true
    }

    override fun performClick(): Boolean {
        super.performClick()
        return true
    }

    private fun spacing(event: MotionEvent): Float {
        if (event.pointerCount < 2) return 0f
        val dx = event.getX(0) - event.getX(1)
        val dy = event.getY(0) - event.getY(1)
        return kotlin.math.sqrt(dx * dx + dy * dy)
    }
}

private class MeshRenderer : GLSurfaceView.Renderer {
    @Volatile private var positions = FloatArray(0)
    @Volatile private var triangles = IntArray(0)
    @Volatile private var triangleFaceIds = IntArray(0)
    private var vertexBuffer: FloatBuffer? = null
    private var indexBuffer: IntBuffer? = null
    private var boundaryBuffer: FloatBuffer? = null
    private var boundaryVertexCount = 0
    private var undercutPointBuffer: FloatBuffer? = null
    private var undercutPointCount = 0
    private var undercutFaceIndexBuffer: IntBuffer? = null
    private var undercutFaceIndexCount = 0
    private val undercutRegionBuffers = mutableListOf<Pair<Int, Pair<IntBuffer, Int>>>()
    private var partingPlaneBuffer: FloatBuffer? = null
    private var partingPlaneVertexCount = 0
    private var modelCenterX = 0f
    private var modelCenterY = 0f
    private var modelCenterZ = 0f
    private var modelScale = 1f
    private var selectedIndexBuffer: IntBuffer? = null
    private var selectedIndexCount = 0
    private var indexCount = 0
    private var program = 0
    private var positionHandle = 0
    private var normalHandle = 0
    private var mvpHandle = 0
    private var colorHandle = 0
    private val selectedFaceIds = linkedSetOf<Int>()
    private var rotationX = 20f
    private var rotationY = -35f
    private var zoomFactor = 1.0f
    private var aspect = 1f
    private val projection = FloatArray(16)
    private val view = FloatArray(16)
    private val model = FloatArray(16)
    private val mvp = FloatArray(16)

    fun setMesh(vertices: FloatArray, indices: IntArray, faceIds: IntArray) {
        if (vertices.size < 9 || indices.size < 3) return
        positions = vertices.copyOf()
        triangles = indices.copyOf()
        triangleFaceIds = if (faceIds.size == indices.size / 3) faceIds.copyOf() else IntArray(0)
        selectedFaceIds.clear()
        undercutPointBuffer = null
        undercutPointCount = 0
        undercutFaceIndexBuffer = null
        undercutFaceIndexCount = 0
        undercutRegionBuffers.clear()
        selectedIndexBuffer = null
        selectedIndexCount = 0
        val minX = (0 until vertices.size step 3).minOf { vertices[it] }
        val maxX = (0 until vertices.size step 3).maxOf { vertices[it] }
        val minY = (1 until vertices.size step 3).minOf { vertices[it] }
        val maxY = (1 until vertices.size step 3).maxOf { vertices[it] }
        val minZ = (2 until vertices.size step 3).minOf { vertices[it] }
        val maxZ = (2 until vertices.size step 3).maxOf { vertices[it] }
        val cx = (minX + maxX) * 0.5f
        val cy = (minY + maxY) * 0.5f
        val cz = (minZ + maxZ) * 0.5f
        modelCenterX = cx
        modelCenterY = cy
        modelCenterZ = cz
        val extent = max(max(maxX - minX, maxY - minY), maxZ - minZ).coerceAtLeast(0.0001f)
        val scale = 2f / extent
        modelScale = scale

        val normals = FloatArray(vertices.size)
        for (i in indices.indices step 3) {
            if (i + 2 >= indices.size) break
            val a = indices[i] * 3
            val b = indices[i + 1] * 3
            val c = indices[i + 2] * 3
            if (a + 2 >= vertices.size || b + 2 >= vertices.size || c + 2 >= vertices.size) continue
            val abx = vertices[b] - vertices[a]
            val aby = vertices[b + 1] - vertices[a + 1]
            val abz = vertices[b + 2] - vertices[a + 2]
            val acx = vertices[c] - vertices[a]
            val acy = vertices[c + 1] - vertices[a + 1]
            val acz = vertices[c + 2] - vertices[a + 2]
            val nx = aby * acz - abz * acy
            val ny = abz * acx - abx * acz
            val nz = abx * acy - aby * acx
            for (v in intArrayOf(a, b, c)) {
                normals[v] += nx
                normals[v + 1] += ny
                normals[v + 2] += nz
            }
        }

        val packed = FloatArray((vertices.size / 3) * 6)
        for (v in 0 until vertices.size / 3) {
            val p = v * 3
            val o = v * 6
            packed[o] = (vertices[p] - cx) * scale
            packed[o + 1] = (vertices[p + 1] - cy) * scale
            packed[o + 2] = (vertices[p + 2] - cz) * scale
            val nx = normals[p]
            val ny = normals[p + 1]
            val nz = normals[p + 2]
            val length = kotlin.math.sqrt(nx * nx + ny * ny + nz * nz).coerceAtLeast(0.00001f)
            packed[o + 3] = nx / length
            packed[o + 4] = ny / length
            packed[o + 5] = nz / length
        }
        vertexBuffer = ByteBuffer.allocateDirect(packed.size * 4).order(ByteOrder.nativeOrder())
            .asFloatBuffer().apply { put(packed); position(0) }
        indexBuffer = ByteBuffer.allocateDirect(indices.size * 4).order(ByteOrder.nativeOrder())
            .asIntBuffer().apply { put(indices); position(0) }
        indexCount = indices.size
    }

    fun setBoundaryEdges(edges: FloatArray) {
        if (edges.size < 6 || edges.size % 6 != 0) {
            boundaryBuffer = null
            boundaryVertexCount = 0
            return
        }
        val packed = FloatArray((edges.size / 3) * 6)
        for (i in edges.indices step 3) {
            val vertex = i / 3
            val out = vertex * 6
            packed[out] = (edges[i] - modelCenterX) * modelScale
            packed[out + 1] = (edges[i + 1] - modelCenterY) * modelScale
            packed[out + 2] = (edges[i + 2] - modelCenterZ) * modelScale
            packed[out + 3] = 0f
            packed[out + 4] = 0f
            packed[out + 5] = 1f
        }
        boundaryBuffer = ByteBuffer.allocateDirect(packed.size * 4).order(ByteOrder.nativeOrder())
            .asFloatBuffer().apply { put(packed); position(0) }
        boundaryVertexCount = edges.size / 3
    }

    fun setUndercutCandidateFaceRegions(faceIds: IntArray, regionIds: IntArray) {
        undercutFaceIndexBuffer = null
        undercutFaceIndexCount = 0
        undercutRegionBuffers.clear()
        if (faceIds.isEmpty() || faceIds.size != regionIds.size ||
            triangleFaceIds.size != triangles.size / 3) return

        val faceToRegion = HashMap<Int, Int>(faceIds.size)
        for (i in faceIds.indices) {
            if (regionIds[i] > 0) faceToRegion[faceIds[i]] = regionIds[i]
        }
        if (faceToRegion.isEmpty()) return

        val grouped = sortedMapOf<Int, ArrayList<Int>>()
        for (triangle in triangleFaceIds.indices) {
            val region = faceToRegion[triangleFaceIds[triangle]] ?: continue
            val indices = grouped.getOrPut(region) { ArrayList() }
            val offset = triangle * 3
            indices.add(triangles[offset])
            indices.add(triangles[offset + 1])
            indices.add(triangles[offset + 2])
        }
        for ((region, list) in grouped) {
            if (list.isEmpty()) continue
            val values = list.toIntArray()
            val buffer = ByteBuffer.allocateDirect(values.size * 4)
                .order(ByteOrder.nativeOrder()).asIntBuffer().apply { put(values); position(0) }
            undercutRegionBuffers.add(region to (buffer to values.size))
        }
    }

    fun setUndercutCandidatePoints(points: FloatArray) {
        if (points.size < 3 || points.size % 3 != 0) {
            undercutPointBuffer = null
            undercutPointCount = 0
            return
        }
        val pointCount = points.size / 3
        val packed = FloatArray(pointCount * 6 * 6)
        val markerRadius = 0.025f
        var out = 0
        for (i in points.indices step 3) {
            val x = (points[i] - modelCenterX) * modelScale
            val y = (points[i + 1] - modelCenterY) * modelScale
            val z = (points[i + 2] - modelCenterZ) * modelScale
            val segments = arrayOf(
                floatArrayOf(x - markerRadius, y, z, x + markerRadius, y, z),
                floatArrayOf(x, y - markerRadius, z, x, y + markerRadius, z),
                floatArrayOf(x, y, z - markerRadius, x, y, z + markerRadius)
            )
            for (segment in segments) {
                for (endpoint in 0..1) {
                    packed[out++] = segment[endpoint * 3]
                    packed[out++] = segment[endpoint * 3 + 1]
                    packed[out++] = segment[endpoint * 3 + 2]
                    packed[out++] = 0f
                    packed[out++] = 0f
                    packed[out++] = 1f
                }
            }
        }
        undercutPointBuffer = ByteBuffer.allocateDirect(packed.size * 4)
            .order(ByteOrder.nativeOrder()).asFloatBuffer().apply { put(packed); position(0) }
        undercutPointCount = pointCount * 6
    }

    fun setPartingPlane(axis: Int, offset: Float) {
        val a = axis.coerceIn(0, 2)
        val d = offset.coerceIn(-1f, 1f)
        val lo = -1.08f
        val hi = 1.08f
        val corners = when (a) {
            0 -> floatArrayOf(d, lo, lo, d, hi, lo, d, hi, hi, d, lo, hi)
            1 -> floatArrayOf(lo, d, lo, hi, d, lo, hi, d, hi, lo, d, hi)
            else -> floatArrayOf(lo, lo, d, hi, lo, d, hi, hi, d, lo, hi, d)
        }
        val packed = FloatArray(4 * 2 * 6)
        for (i in 0 until 4) {
            val j = ((i + 1) % 4)
            for (endpoint in 0..1) {
                val source = if (endpoint == 0) i * 3 else j * 3
                val out = (i * 2 + endpoint) * 6
                packed[out] = corners[source]
                packed[out + 1] = corners[source + 1]
                packed[out + 2] = corners[source + 2]
                packed[out + 3] = 0f
                packed[out + 4] = 0f
                packed[out + 5] = 1f
            }
        }
        partingPlaneBuffer = ByteBuffer.allocateDirect(packed.size * 4)
            .order(ByteOrder.nativeOrder()).asFloatBuffer().apply { put(packed); position(0) }
        partingPlaneVertexCount = 8
    }

    fun rotate(dx: Float, dy: Float) {
        rotationY += dx * 0.55f
        rotationX = (rotationX + dy * 0.55f).coerceIn(-89f, 89f)
    }

    fun zoom(factor: Float) {
        zoomFactor = (zoomFactor * factor).coerceIn(0.25f, 8f)
    }

    fun resetView() {
        rotationX = 20f
        rotationY = -35f
        zoomFactor = 1.0f
    }

    fun pick(screenX: Float, screenY: Float, width: Int, height: Int): IntArray {
        val vb = vertexBuffer ?: return intArrayOf()
        if (width <= 0 || height <= 0 || indexCount < 3) return intArrayOf()
        Matrix.setLookAtM(view, 0, 0f, 0f, 4.2f / zoomFactor, 0f, 0f, 0f, 0f, 1f, 0f)
        Matrix.setIdentityM(model, 0)
        Matrix.rotateM(model, 0, rotationX, 1f, 0f, 0f)
        Matrix.rotateM(model, 0, rotationY, 0f, 1f, 0f)
        Matrix.multiplyMM(mvp, 0, view, 0, model, 0)
        Matrix.multiplyMM(mvp, 0, projection, 0, mvp, 0)
        val inverse = FloatArray(16)
        if (!Matrix.invertM(inverse, 0, mvp, 0)) return intArrayOf()
        val nx = 2f * screenX / width - 1f
        val ny = 1f - 2f * screenY / height
        val near = FloatArray(4)
        val far = FloatArray(4)
        Matrix.multiplyMV(near, 0, inverse, 0, floatArrayOf(nx, ny, -1f, 1f), 0)
        Matrix.multiplyMV(far, 0, inverse, 0, floatArrayOf(nx, ny, 1f, 1f), 0)
        if (kotlin.math.abs(near[3]) < 1e-7f || kotlin.math.abs(far[3]) < 1e-7f) return intArrayOf()
        val ox = near[0] / near[3]
        val oy = near[1] / near[3]
        val oz = near[2] / near[3]
        val dx = far[0] / far[3] - ox
        val dy = far[1] / far[3] - oy
        val dz = far[2] / far[3] - oz
        var closest = Float.POSITIVE_INFINITY
        var hit = -1
        for (t in 0 until indexCount / 3) {
            val ia = triangles[t * 3] * 6
            val ib = triangles[t * 3 + 1] * 6
            val ic = triangles[t * 3 + 2] * 6
            if (ia + 2 >= vb.capacity() || ib + 2 >= vb.capacity() || ic + 2 >= vb.capacity()) continue
            val ax = vb.get(ia); val ay = vb.get(ia + 1); val az = vb.get(ia + 2)
            val e1x = vb.get(ib) - ax; val e1y = vb.get(ib + 1) - ay; val e1z = vb.get(ib + 2) - az
            val e2x = vb.get(ic) - ax; val e2y = vb.get(ic + 1) - ay; val e2z = vb.get(ic + 2) - az
            val px = dy * e2z - dz * e2y
            val py = dz * e2x - dx * e2z
            val pz = dx * e2y - dy * e2x
            val det = e1x * px + e1y * py + e1z * pz
            if (kotlin.math.abs(det) < 1e-7f) continue
            val invDet = 1f / det
            val tx = ox - ax; val ty = oy - ay; val tz = oz - az
            val u = (tx * px + ty * py + tz * pz) * invDet
            if (u < 0f || u > 1f) continue
            val qx = ty * e1z - tz * e1y
            val qy = tz * e1x - tx * e1z
            val qz = tx * e1y - ty * e1x
            val v = (dx * qx + dy * qy + dz * qz) * invDet
            if (v < 0f || u + v > 1f) continue
            val distance = (e2x * qx + e2y * qy + e2z * qz) * invDet
            if (distance > 0f && distance < closest) {
                closest = distance
                hit = t
            }
        }
        val hitFaceId = if (hit < 0) -1 else if (triangleFaceIds.size == indexCount / 3) triangleFaceIds[hit] else hit + 1
        if (hitFaceId < 0) {
            selectedFaceIds.clear()
        } else if (!selectedFaceIds.add(hitFaceId)) {
            selectedFaceIds.remove(hitFaceId)
        }
        val selected = ArrayList<Int>()
        if (selectedFaceIds.isNotEmpty()) {
            for (triangle in 0 until indexCount / 3) {
                val faceId = if (triangleFaceIds.size == indexCount / 3) triangleFaceIds[triangle] else triangle + 1
                if (faceId in selectedFaceIds) {
                    selected.add(triangles[triangle * 3])
                    selected.add(triangles[triangle * 3 + 1])
                    selected.add(triangles[triangle * 3 + 2])
                }
            }
        }
        if (selected.isNotEmpty()) {
            val selectedArray = selected.toIntArray()
            selectedIndexBuffer = ByteBuffer.allocateDirect(selectedArray.size * 4)
                .order(ByteOrder.nativeOrder()).asIntBuffer().apply { put(selectedArray); position(0) }
            selectedIndexCount = selectedArray.size
        } else {
            selectedIndexBuffer = null
            selectedIndexCount = 0
        }
        return selectedFaceIds.toIntArray()
    }

    override fun onSurfaceCreated(gl: GL10?, config: EGLConfig?) {
        GLES20.glClearColor(0.035f, 0.047f, 0.065f, 1f)
        GLES20.glEnable(GLES20.GL_DEPTH_TEST)
        GLES20.glEnable(GLES20.GL_CULL_FACE)
        val vertexShader = """
            attribute vec3 aPosition;
            attribute vec3 aNormal;
            uniform mat4 uMvp;
            varying float vLight;
            void main() {
                vec3 n = normalize(aNormal);
                vLight = 0.32 + 0.68 * max(dot(n, normalize(vec3(0.35, 0.7, 0.8))), 0.0);
                gl_Position = uMvp * vec4(aPosition, 1.0);
            }
        """.trimIndent()
        val fragmentShader = """
            precision mediump float;
            varying float vLight;
            uniform vec3 uColor;
            void main() {
                gl_FragColor = vec4(uColor * vLight, 1.0);
            }
        """.trimIndent()
        program = GLES20.glCreateProgram().also {
            GLES20.glAttachShader(it, compile(GLES20.GL_VERTEX_SHADER, vertexShader))
            GLES20.glAttachShader(it, compile(GLES20.GL_FRAGMENT_SHADER, fragmentShader))
            GLES20.glLinkProgram(it)
        }
        positionHandle = GLES20.glGetAttribLocation(program, "aPosition")
        normalHandle = GLES20.glGetAttribLocation(program, "aNormal")
        mvpHandle = GLES20.glGetUniformLocation(program, "uMvp")
        colorHandle = GLES20.glGetUniformLocation(program, "uColor")
    }

    override fun onSurfaceChanged(gl: GL10?, width: Int, height: Int) {
        GLES20.glViewport(0, 0, width, height)
        aspect = width.toFloat() / height.coerceAtLeast(1)
        Matrix.perspectiveM(projection, 0, 42f, aspect, 0.1f, 50f)
    }

    override fun onDrawFrame(gl: GL10?) {
        GLES20.glClear(GLES20.GL_COLOR_BUFFER_BIT or GLES20.GL_DEPTH_BUFFER_BIT)
        val vb = vertexBuffer ?: return
        val ib = indexBuffer ?: return
        if (indexCount == 0) return
        Matrix.setLookAtM(view, 0, 0f, 0f, 4.2f / zoomFactor, 0f, 0f, 0f, 0f, 1f, 0f)
        Matrix.setIdentityM(model, 0)
        Matrix.rotateM(model, 0, rotationX, 1f, 0f, 0f)
        Matrix.rotateM(model, 0, rotationY, 0f, 1f, 0f)
        Matrix.multiplyMM(mvp, 0, view, 0, model, 0)
        Matrix.multiplyMM(mvp, 0, projection, 0, mvp, 0)
        GLES20.glUseProgram(program)
        GLES20.glUniformMatrix4fv(mvpHandle, 1, false, mvp, 0)
        GLES20.glUniform3f(colorHandle, 0.38f, 0.67f, 0.88f)
        vb.position(0)
        GLES20.glEnableVertexAttribArray(positionHandle)
        GLES20.glVertexAttribPointer(positionHandle, 3, GLES20.GL_FLOAT, false, 24, vb)
        vb.position(3)
        GLES20.glEnableVertexAttribArray(normalHandle)
        GLES20.glVertexAttribPointer(normalHandle, 3, GLES20.GL_FLOAT, false, 24, vb)
        ib.position(0)
        GLES20.glDrawElements(GLES20.GL_TRIANGLES, indexCount, GLES20.GL_UNSIGNED_INT, ib)
        val selected = selectedIndexBuffer
        if (selected != null && selectedIndexCount > 0) {
            GLES20.glUniform3f(colorHandle, 1f, 0.55f, 0.12f)
            GLES20.glEnable(GLES20.GL_POLYGON_OFFSET_FILL)
            GLES20.glPolygonOffset(-1f, -1f)
            selected.position(0)
            GLES20.glDrawElements(GLES20.GL_TRIANGLES, selectedIndexCount, GLES20.GL_UNSIGNED_INT, selected)
            GLES20.glDisable(GLES20.GL_POLYGON_OFFSET_FILL)
        }
        if (undercutRegionBuffers.isNotEmpty()) {
            val palette = arrayOf(
                floatArrayOf(1f, 0.20f, 0.22f),
                floatArrayOf(1f, 0.58f, 0.12f),
                floatArrayOf(0.10f, 0.78f, 1f),
                floatArrayOf(0.95f, 0.82f, 0.12f),
                floatArrayOf(0.72f, 0.38f, 1f),
                floatArrayOf(0.12f, 0.88f, 0.52f),
                floatArrayOf(1f, 0.36f, 0.68f),
                floatArrayOf(0.55f, 0.78f, 1f)
            )
            GLES20.glEnable(GLES20.GL_POLYGON_OFFSET_FILL)
            GLES20.glPolygonOffset(-2f, -2f)
            for ((region, data) in undercutRegionBuffers) {
                val color = palette[(region - 1) % palette.size]
                GLES20.glUniform3f(colorHandle, color[0], color[1], color[2])
                val buffer = data.first
                buffer.position(0)
                GLES20.glDrawElements(GLES20.GL_TRIANGLES, data.second,
                    GLES20.GL_UNSIGNED_INT, buffer)
            }
            GLES20.glDisable(GLES20.GL_POLYGON_OFFSET_FILL)
        } else {
            val candidateFaces = undercutFaceIndexBuffer
            if (candidateFaces != null && undercutFaceIndexCount > 0) {
                GLES20.glUniform3f(colorHandle, 1f, 0.18f, 0.22f)
                GLES20.glEnable(GLES20.GL_POLYGON_OFFSET_FILL)
                GLES20.glPolygonOffset(-2f, -2f)
                candidateFaces.position(0)
                GLES20.glDrawElements(GLES20.GL_TRIANGLES, undercutFaceIndexCount,
                    GLES20.GL_UNSIGNED_INT, candidateFaces)
                GLES20.glDisable(GLES20.GL_POLYGON_OFFSET_FILL)
            }
        }
        val boundary = boundaryBuffer
        val plane = partingPlaneBuffer
        val undercutPoints = undercutPointBuffer
        if (undercutPoints != null && undercutPointCount > 0) {
            GLES20.glUniform3f(colorHandle, 1f, 0.12f, 0.16f)
            GLES20.glDisable(GLES20.GL_DEPTH_TEST)
            undercutPoints.position(0)
            GLES20.glVertexAttribPointer(positionHandle, 3, GLES20.GL_FLOAT, false, 24, undercutPoints)
            undercutPoints.position(3)
            GLES20.glVertexAttribPointer(normalHandle, 3, GLES20.GL_FLOAT, false, 24, undercutPoints)
            GLES20.glDrawArrays(GLES20.GL_LINES, 0, undercutPointCount)
            GLES20.glEnable(GLES20.GL_DEPTH_TEST)
        }
        if (plane != null && partingPlaneVertexCount > 0) {
            GLES20.glUniform3f(colorHandle, 0.72f, 0.45f, 1f)
            GLES20.glDisable(GLES20.GL_DEPTH_TEST)
            GLES20.glLineWidth(4f)
            plane.position(0)
            GLES20.glVertexAttribPointer(positionHandle, 3, GLES20.GL_FLOAT, false, 24, plane)
            plane.position(3)
            GLES20.glVertexAttribPointer(normalHandle, 3, GLES20.GL_FLOAT, false, 24, plane)
            GLES20.glDrawArrays(GLES20.GL_LINES, 0, partingPlaneVertexCount)
            GLES20.glEnable(GLES20.GL_DEPTH_TEST)
        }
        if (boundary != null && boundaryVertexCount > 0) {
            GLES20.glUniform3f(colorHandle, 0.25f, 1f, 0.55f)
            GLES20.glDisable(GLES20.GL_DEPTH_TEST)
            GLES20.glLineWidth(3f)
            boundary.position(0)
            GLES20.glVertexAttribPointer(positionHandle, 3, GLES20.GL_FLOAT, false, 24, boundary)
            boundary.position(3)
            GLES20.glVertexAttribPointer(normalHandle, 3, GLES20.GL_FLOAT, false, 24, boundary)
            GLES20.glDrawArrays(GLES20.GL_LINES, 0, boundaryVertexCount)
            GLES20.glEnable(GLES20.GL_DEPTH_TEST)
        }
        GLES20.glDisableVertexAttribArray(positionHandle)
        GLES20.glDisableVertexAttribArray(normalHandle)
    }

    private fun compile(type: Int, source: String): Int {
        val shader = GLES20.glCreateShader(type)
        GLES20.glShaderSource(shader, source)
        GLES20.glCompileShader(shader)
        return shader
    }
}
