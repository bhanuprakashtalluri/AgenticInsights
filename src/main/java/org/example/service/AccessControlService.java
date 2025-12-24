package org.example.service;

import org.example.model.Employee;

public class AccessControlService {

    public boolean canCreateEmployee(String role, Employee actor,
                                     Long reqManagerId, Long reqUnitId, String reqRole) {
        if (role == null) return false;
        String r = role.toUpperCase();
        if (r.contains("ADMIN")) return true;
        if (r.contains("MANAGER")) {
            if (actor == null) return false;
            Long myUnit = actor.getUnitId();
            if (reqUnitId != null && myUnit != null && !reqUnitId.equals(myUnit)) return false;
            return reqRole == null || !reqRole.equalsIgnoreCase("admin");
        }
        if (r.contains("TEAMLEAD")) {
            if (actor == null) return false;
            Long myUnit = actor.getUnitId();
            Long myId = actor.getId();
            Long mId = (reqManagerId == null ? myId : reqManagerId);
            Long uId = (reqUnitId == null ? myUnit : reqUnitId);
            if (!myId.equals(mId)) return false;
            if (myUnit != null && uId != null && !myUnit.equals(uId)) return false;
            if (reqRole != null && (reqRole.equalsIgnoreCase("manager") || reqRole.equalsIgnoreCase("admin"))) return false;
            return true;
        }
        return false;
    }

    public boolean canUpdateEmployee(String role, Employee actor, Employee target,
                                     Long newManagerId, Long newUnitId, String newRole) {
        if (role == null) return false;
        String r = role.toUpperCase();
        if (r.contains("ADMIN")) return true; // owner
        if (r.contains("MANAGER")) {
            if (actor == null) return false;
            if (target.getUnitId() == null || !target.getUnitId().equals(actor.getUnitId())) return false;
            if (newRole != null && newRole.equalsIgnoreCase("admin")) return false;
            if (newUnitId != null && actor.getUnitId() != null && !newUnitId.equals(actor.getUnitId())) return false;
            return true;
        }
        if (r.contains("TEAMLEAD")) {
            if (actor == null) return false;
            if (target.getManagerId() == null || !target.getManagerId().equals(actor.getId())) return false;
            if (newManagerId != null && !newManagerId.equals(actor.getId())) return false;
            if (newUnitId != null && actor.getUnitId() != null && !newUnitId.equals(actor.getUnitId())) return false;
            if (newRole != null && (newRole.equalsIgnoreCase("manager") || newRole.equalsIgnoreCase("admin"))) return false;
            return true;
        }
        return false;
    }

    public boolean canDeleteEmployee(String role, Employee actor, Employee target) {
        if (role == null) return false;
        String r = role.toUpperCase();
        if (r.contains("ADMIN")) return true; // owner
        if (r.contains("MANAGER")) {
            if (actor == null) return false;
            return target.getUnitId() != null && target.getUnitId().equals(actor.getUnitId());
        }
        if (r.contains("TEAMLEAD")) {
            if (actor == null) return false;
            return target.getManagerId() != null && target.getManagerId().equals(actor.getId());
        }
        return false;
    }

    public boolean canChangeRole(String role, Employee actor, Employee target, String newRole) {
        if (role == null) return false;
        String r = role.toUpperCase();
        if (r.contains("ADMIN")) return true; // owner
        if (r.contains("MANAGER")) {
            if (actor == null) return false;
            if (target.getUnitId() == null || !target.getUnitId().equals(actor.getUnitId())) return false;
            if (newRole != null && newRole.equalsIgnoreCase("admin")) return false;
            return true;
        }
        if (r.contains("TEAMLEAD")) {
            if (actor == null) return false;
            if (target.getManagerId() == null || !target.getManagerId().equals(actor.getId())) return false;
            // Teamlead may only flip between employee and teamlead
            String current = target.getRole() == null ? "employee" : target.getRole().toLowerCase();
            String desired = newRole == null ? current : newRole.toLowerCase();
            boolean okPromote = current.equals("employee") && desired.equals("teamlead");
            boolean okDemote = current.equals("teamlead") && desired.equals("employee");
            return okPromote || okDemote;
        }
        return false;
    }
}
