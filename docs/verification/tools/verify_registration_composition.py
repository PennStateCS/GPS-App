"""Independent ground-truth check of SurReal AR registration composition.

Reimplements, from the DOCUMENTED conventions only (not from the app's code path),
  renderer:  p = T(nudge) . Ry(yaw) . Rx(pitch) . Rz(roll) . (S*q - anchorPoint)
  frames:    anchor EUS: east=+X, up=+Y, north=-Z
  solver:    HeadingTransform.apply(e,n,u) = ( c*e+s*n+te, -s*e+c*n+tn, u+tu ),
             c=cos(h), s=sin(h)  => positive h is CLOCKWISE in (east,north)
and checks that the app's rule
  move_enu = Rc*n_enu + t - n_enu ,  yaw' = yaw - h
reproduces p' = Rc*p + t exactly, for many random placements.
"""
import math, random

def rotY(a):
    c,s=math.cos(a),math.sin(a)
    return [[c,0,s],[0,1,0],[-s,0,c]]
def rotX(a):
    c,s=math.cos(a),math.sin(a)
    return [[1,0,0],[0,c,-s],[0,s,c]]
def rotZ(a):
    c,s=math.cos(a),math.sin(a)
    return [[c,-s,0],[s,c,0],[0,0,1]]
def mm(A,B): return [[sum(A[i][k]*B[k][j] for k in range(3)) for j in range(3)] for i in range(3)]
def mv(A,v): return [sum(A[i][k]*v[k] for k in range(3)) for i in range(3)]
def add(a,b): return [a[i]+b[i] for i in range(3)]
def sub(a,b): return [a[i]-b[i] for i in range(3)]

def eus_to_enu(v):  # (x=east, y=up, z=south) -> (east, north, up)
    return [v[0], -v[2], v[1]]
def enu_to_eus(v):  # (east, north, up) -> (x, y, z)
    return [v[0], v[2], -v[1]]

def heading_apply(h, t, p_enu):
    """HeadingTransform.apply, exactly as in ControlPointCalibration.kt:33-36."""
    c,s=math.cos(h),math.sin(h)
    e,n,u=p_enu
    return [c*e+s*n+t[0], -s*e+c*n+t[1], u+t[2]]

def renderer_point(q, yaw, pitch, roll, nudge_eus, anchor_pt, scale):
    """p = T(nudge) . Ry . Rx . Rz . (S*q - anchorPoint), in anchor EUS metres."""
    Rm = mm(mm(rotY(yaw), rotX(pitch)), rotZ(roll))
    inner = sub([scale*c for c in q], anchor_pt)
    return add(mv(Rm, inner), nudge_eus)

random.seed(20261129)
worst = 0.0
worst_naive = 0.0
N = 20000
for _ in range(N):
    q         = [random.uniform(-50,50) for _ in range(3)]
    yaw       = math.radians(random.uniform(-180,180))
    pitch     = math.radians(random.uniform(-30,30))
    roll      = math.radians(random.uniform(-30,30))
    nudge_eus = [random.uniform(-200,200) for _ in range(3)]
    anchor_pt = [random.uniform(-10,10) for _ in range(3)]
    scale     = random.uniform(0.1,10)
    h         = math.radians(random.uniform(-180,180))   # correction heading, clockwise
    t         = [random.uniform(-5,5) for _ in range(3)] # correction translation, ENU

    # --- truth: apply the correction to the rendered point directly, in ENU ---
    p_eus  = renderer_point(q, yaw, pitch, roll, nudge_eus, anchor_pt, scale)
    p_enu  = eus_to_enu(p_eus)
    truth  = heading_apply(h, t, p_enu)

    # --- the app's rule: rotate the OUTER nudge, difference it, and add -h to yaw ---
    n_enu    = eus_to_enu(nudge_eus)
    move_enu = sub(heading_apply(h, t, n_enu), n_enu)          # Rc*n + t - n
    new_nudge_eus = add(nudge_eus, enu_to_eus(move_enu))       # nudge() is additive
    new_yaw  = yaw - h                                          # yawDeg += -headingDeg
    got_enu  = eus_to_enu(renderer_point(q, new_yaw, pitch, roll, new_nudge_eus, anchor_pt, scale))
    worst = max(worst, max(abs(a-b) for a,b in zip(truth, got_enu)))

    # --- the naive rule the brief warns about: n += t, yaw += -h (no lever arm) ---
    naive_nudge = add(nudge_eus, enu_to_eus(t))
    naive_enu = eus_to_enu(renderer_point(q, new_yaw, pitch, roll, naive_nudge, anchor_pt, scale))
    worst_naive = max(worst_naive, max(abs(a-b) for a,b in zip(truth, naive_enu)))

print("cases                                  :", N)
print("max |error| of the APP's composition   : %.3e m" % worst)
print("max |error| of the NAIVE n+t rule      : %.3e m" % worst_naive)
print()
print("VERDICT:", "app composition EXACT" if worst < 1e-9 else "APP COMPOSITION WRONG")
