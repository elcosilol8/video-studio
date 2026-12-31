# 63 — 3D por capas (layered 3D)

## What it is

A complete software 3D stack for layered scenes: math, camera, meshes,
lighting, a z-buffer rasteriser and a glTF 2.0 subset parser. 3D content
renders into an RGBA framebuffer band that composites with 2D layers in
stack order — that is the "por capas" contract.

Package: `com.rotalex.videostudio.core.engine.three`

## Files

| File | Contents |
|---|---|
| `Vec.kt` | `Vec2/3/4`, AABB, bounding sphere (Ritter), plane, ray (sphere/AABB/triangle/plane) |
| `Mat.kt` | `Mat3`, `Mat4` (compose, inverse, normal matrix, perspective/ortho, lookAt, TRS decompose) |
| `Quaternion.kt` | Hamilton product, slerp/nlerp, axis-angle, Euler XYZ, from-to, look rotation, matrix extraction |
| `Camera.kt` | Perspective/ortho camera, projection, screen rays, frustum planes/culling, parallax, orbit rig, camera moves |
| `Mesh.kt` | Indexed mesh, normals (smooth/flat), bounds, volume/area, primitives: box, sphere, icosphere, cylinder, cone, plane, quad, torus, disc |
| `Lighting.kt` | Materials (Blinn-Phong + metalness/roughness mapping), ambient/directional/point/spot/hemisphere, Fresnel, fog, ACES/Reinhard, sRGB |
| `Rasterizer.kt` | Framebuffer + z-buffer, perspective-correct interpolation, textures (wrap/filter/mips), near-plane clipping, lines/rects |
| `Scene3D.kt` | Scene graph, renderer (opaque front-to-back, transparent back-to-front), fog, 2.5D layer bands + compositing |
| `GltfParser.kt` | glTF 2.0 subset: nodes, meshes, PBR materials, embedded base64 buffers, animations (linear/step/cubic-spline) |

## Conventions

- Right-handed, Y up, camera looks down −Z. NDC z in [−1, 1] (OpenGL /
  glTF convention).
- Column-vector math: `parent * child` applies the child first.
- Double precision everywhere; float only in the depth buffer.
- Screen space is pixels, origin top-left, y down — same as 2D layers.

## Determinism

Rendering is a pure function of scene + camera + lights: same input,
byte-identical framebuffer (asserted in tests). No GPU, no driver
variance, chunk-safe.

## glTF subset — supported / not

Supported: scenes, nodes (TRS or matrix), triangle primitives with
POSITION/NORMAL/TEXCOORD_0/COLOR_0 + indices, metallic-roughness
materials, alpha modes, embedded (data-URI) buffers, external buffers
via resolver callback, node animations.

Reported as warnings and skipped: skins, morph targets, cameras,
non-triangle primitives. Character skinning belongs to the rig lane;
this subset targets props and set pieces.

## Performance notes

Software rasterisation is for layered video frames, not real-time
games: a 160×120 test cube renders in milliseconds; full-HD scenes with
many triangles are the scheduler's problem (chunked, cached by the
engine lane), not this layer's. Frustum culling, opaque sorting and
mipmapped textures keep the constant factor sane.

## Usage

```kotlin
val root = Node3D("root")
val cube = Node3D("cube").apply {
    mesh = MeshPrimitives.cube(2.0)
    material = Material3(albedo = Color3(0.9, 0.3, 0.2))
    transform = Transform3D(rotation = Quaternion.fromEulerXYZ(0.4, 0.6, 0.0))
}
root.addChild(cube)
val buffer = FrameBuffer(1080, 1920)
SceneRenderer().render(root, Camera3D(position = Vec3(0.0, 0.0, 6.0)), buffer,
    extraLights = listOf(Light3.Ambient(intensity = 0.35)))
```

## Tests

`ThreeMathTest.kt`, `ThreeRenderTest.kt` — vector/matrix/quaternion
algebra, projection, frustum, primitives, lighting falloff, depth
ordering, determinism, layer compositing, glTF parse + animation samplers.
