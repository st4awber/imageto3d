package com.zhongguan.imageto3d.render

/**
 * 着色器源码（GLES 3.0 / GLSL ES 300）。
 *
 * 光照方案：单方向光（主光）+ 半球环境光。
 * 不使用 PBR，浮雕网格的高频细节靠纹理，法线只承担明暗体积感。
 */
object GlShaders {

    const val MESH_VERTEX = """
        #version 300 es
        precision highp float;

        layout(location = 0) in vec3 aPosition;
        layout(location = 1) in vec3 aNormal;
        layout(location = 2) in vec2 aTexCoord;

        uniform mat4 uViewProjection;
        uniform mat4 uModel;
        uniform mat3 uNormalMatrix;

        out vec3 vWorldPos;
        out vec3 vNormal;
        out vec2 vTexCoord;

        void main() {
            vec4 world = uModel * vec4(aPosition, 1.0);
            vWorldPos = world.xyz;
            vNormal = normalize(uNormalMatrix * aNormal);
            vTexCoord = aTexCoord;
            gl_Position = uViewProjection * world;
        }
    """

    const val MESH_FRAGMENT = """
        #version 300 es
        precision highp float;

        in vec3 vWorldPos;
        in vec3 vNormal;
        in vec2 vTexCoord;

        uniform sampler2D uTexture;
        uniform vec3 uCameraPos;
        uniform float uUseTexture;
        uniform vec3 uBaseColor;

        out vec4 fragColor;

        void main() {
            vec3 n = normalize(vNormal);

            // 主方向光（从左上前方打过来）
            vec3 lightDir = normalize(vec3(-0.4, 0.7, 0.6));
            float ndl = max(dot(n, lightDir), 0.0);
            float diffuse = ndl * 0.75;

            // 半球环境光：法线朝上偏亮（天空），朝下偏暗（地面）
            float hemi = n.y * 0.5 + 0.5;
            vec3 skyColor = vec3(0.42, 0.46, 0.52);
            vec3 groundColor = vec3(0.14, 0.13, 0.12);
            vec3 ambient = mix(groundColor, skyColor, hemi) * 0.55;

            // 轻微高光，让起伏更立体
            vec3 viewDir = normalize(uCameraPos - vWorldPos);
            vec3 halfVec = normalize(lightDir + viewDir);
            float spec = pow(max(dot(n, halfVec), 0.0), 24.0) * 0.18;

            vec3 albedo = uUseTexture > 0.5 ? texture(uTexture, vTexCoord).rgb : uBaseColor;
            vec3 color = albedo * (ambient + diffuse) + vec3(spec);

            // 简易 gamma，避免暗部死黑
            color = pow(color, vec3(1.0 / 1.15));
            fragColor = vec4(color, 1.0);
        }
    """

    const val POINT_VERTEX = """
        #version 300 es
        precision highp float;

        layout(location = 0) in vec3 aPosition;
        layout(location = 1) in vec3 aColor;

        uniform mat4 uViewProjection;
        uniform mat4 uModel;
        uniform float uPointSize;

        out vec3 vColor;

        void main() {
            vColor = aColor;
            vec4 world = uModel * vec4(aPosition, 1.0);
            gl_Position = uViewProjection * world;
            gl_PointSize = uPointSize;
        }
    """

    const val POINT_FRAGMENT = """
        #version 300 es
        precision highp float;

        in vec3 vColor;
        out vec4 fragColor;

        void main() {
            // 圆形点精灵
            vec2 d = gl_PointCoord - vec2(0.5);
            if (dot(d, d) > 0.25) discard;
            fragColor = vec4(vColor, 1.0);
        }
    """

    /** 编译着色器并链接程序；失败时抛出带日志的异常，便于真机排障。 */
    fun buildProgram(vertexSrc: String, fragmentSrc: String): Int {
        val vs = compile(android.opengl.GLES30.GL_VERTEX_SHADER, vertexSrc)
        val fs = compile(android.opengl.GLES30.GL_FRAGMENT_SHADER, fragmentSrc)
        val program = android.opengl.GLES30.glCreateProgram()
        android.opengl.GLES30.glAttachShader(program, vs)
        android.opengl.GLES30.glAttachShader(program, fs)
        android.opengl.GLES30.glLinkProgram(program)

        val status = IntArray(1)
        android.opengl.GLES30.glGetProgramiv(program, android.opengl.GLES30.GL_LINK_STATUS, status, 0)
        if (status[0] == 0) {
            val log = android.opengl.GLES30.glGetProgramInfoLog(program)
            android.opengl.GLES30.glDeleteProgram(program)
            throw IllegalStateException("着色器链接失败：$log")
        }
        android.opengl.GLES30.glDeleteShader(vs)
        android.opengl.GLES30.glDeleteShader(fs)
        return program
    }

    private fun compile(type: Int, src: String): Int {
        val shader = android.opengl.GLES30.glCreateShader(type)
        android.opengl.GLES30.glShaderSource(shader, src)
        android.opengl.GLES30.glCompileShader(shader)
        val status = IntArray(1)
        android.opengl.GLES30.glGetShaderiv(shader, android.opengl.GLES30.GL_COMPILE_STATUS, status, 0)
        if (status[0] == 0) {
            val log = android.opengl.GLES30.glGetShaderInfoLog(shader)
            android.opengl.GLES30.glDeleteShader(shader)
            throw IllegalStateException("着色器编译失败（type=$type）：$log")
        }
        return shader
    }
}
