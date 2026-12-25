// 다른 플레이어 같은 움직이는 물체(엔티티)를 박스로 그리는 셰이더.
//
// 정점 버퍼가 두 개다.
// - 0번(정점마다): 단위 큐브의 꼭짓점과 법선. 모든 박스가 같이 쓴다.
// - 1번(인스턴스마다): 박스마다 다른 모델 행렬과 색. draw(36, 박스 수)로 한 번에 그리면
//   GPU가 박스마다 큐브 36개 정점을 다시 돌리면서, 1번 버퍼에서는 그 박스의 값을 읽는다 (인스턴싱).
//
// 조명과 안개는 block.wgsl과 같은 식을 써서 블록과 같은 세계에 있는 것처럼 보이게 한다.

struct GlobalUniforms {
  viewProj  : mat4x4<f32>,
  cameraPos : vec3<f32>,
  _pad0     : f32,
  sunDir    : vec3<f32>,
  _pad1     : f32,
  fogColor  : vec3<f32>,
  fogDensity: f32,
};

@group(0) @binding(0) var<uniform> global : GlobalUniforms;

struct VertexInput {
  @location(0) position   : vec3<f32>,
  @location(1) normal     : vec3<f32>,
  // 정점 속성 하나는 최대 vec4라서 mat4x4를 그대로 넘길 수 없다. 열 네 개로 쪼개 받아 다시 묶는다.
  @location(2) model0     : vec4<f32>,
  @location(3) model1     : vec4<f32>,
  @location(4) model2     : vec4<f32>,
  @location(5) model3     : vec4<f32>,
  @location(6) color      : vec3<f32>,
  @location(7) frontColor : vec3<f32>,
};

struct VertexOutput {
  @builtin(position) clipPos  : vec4<f32>,
  @location(0)       worldPos : vec3<f32>,
  @location(1)       normal   : vec3<f32>,
  @location(2)       color    : vec3<f32>,
};

@vertex
fn vs_main(in: VertexInput) -> VertexOutput {
  let model = mat4x4<f32>(in.model0, in.model1, in.model2, in.model3);
  let worldPos = model * vec4<f32>(in.position, 1.0);

  var out: VertexOutput;
  out.clipPos = global.viewProj * worldPos;
  out.worldPos = worldPos.xyz;
  // 법선은 방향이라 w = 0으로 곱해 이동을 빼고, 크기 변환으로 늘어난 길이는 normalize로 되돌린다.
  // 일반적인 메시는 크기가 축마다 다르면(비균등 스케일) 법선이 기울어 역전치 행렬이 필요하다.
  // 박스는 면 법선이 모두 로컬 축과 나란해서, 축별로 늘려도 방향이 바뀌지 않아 이걸로 충분하다.
  out.normal = normalize((model * vec4<f32>(in.normal, 0.0)).xyz);
  // 로컬 -Z가 앞(보는 방향)이다. 앞면만 다른 색으로 칠해 얼굴을 표시한다.
  out.color = select(in.color, in.frontColor, in.normal.z < -0.5);
  return out;
}

@fragment
fn fs_main(in: VertexOutput) -> @location(0) vec4<f32> {
  let nDotL = max(dot(in.normal, global.sunDir), 0.0);
  var color = in.color * (0.35 + nDotL * 0.65);

  let dist = distance(in.worldPos, global.cameraPos);
  let fog = clamp(1.0 - exp(-dist * global.fogDensity * dist * global.fogDensity), 0.0, 1.0);
  color = mix(color, global.fogColor, fog);

  return vec4<f32>(color, 1.0);
}
