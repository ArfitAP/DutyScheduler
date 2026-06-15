package com.duty.scheduler.DTO;

public class ChangePasswordDTO {
	String username;

	String newPassword;

	public ChangePasswordDTO() {
	}

	public ChangePasswordDTO(String username, String newPassword) {
		this.username = username;
		this.newPassword = newPassword;
	}

	public String getUsername() {
		return username;
	}

	public void setUsername(String username) {
		this.username = username;
	}

	public String getNewPassword() {
		return newPassword;
	}

	public void setNewPassword(String newPassword) {
		this.newPassword = newPassword;
	}
}
